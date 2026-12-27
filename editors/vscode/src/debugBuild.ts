import * as vscode from "vscode";
import { spawn, type ChildProcess } from "node:child_process";
import { realpath } from "node:fs/promises";
import { basename, isAbsolute, normalize, relative, resolve, sep } from "node:path";
import type { DebugProtocol as DAP } from "@vscode/debugprotocol";
import type { Banda } from "./banda";
import { availablePort, DebugTransport } from "./debugTransport";
import { type DebugEvent, type Frame, type Value, PauseReason, Stepping } from "./starlark_debugging_pb";

const type = "trufflestar-build";

// Bazel 9.4 transmits Location.file() in its internal byte-string encoding.
function wirePath(file: string) {
    return Buffer.from(file.split(sep).join("/"), "utf8").toString("latin1");
}

function diskPath(file: string) {
    const path = Buffer.from(file, "latin1").toString("utf8");
    return normalize(wirePath(path) === file ? path : file);
}

export function debugBuild(folder: vscode.WorkspaceFolder, target: string) {
    return vscode.debug.startDebugging(folder, { name: "Banda · " + target, type, request: "launch", target });
}

export function registerBuildDebugger(context: vscode.ExtensionContext, banda: Banda) {
    context.subscriptions.push(
        vscode.debug.registerDebugConfigurationProvider(type, {
            async resolveDebugConfigurationWithSubstitutedVariables(folder, launch) {
                if (!folder || !vscode.workspace.isTrusted) return;
                if (typeof launch.target !== "string" || !launch.target.trim() ||
                    /[\r\n\0]/.test(launch.target) || launch.target.trim().startsWith("-")) {
                    void vscode.window.showErrorMessage("Enter a Bazel target or pattern such as //app:all.");
                    return;
                }
                launch.target = launch.target.trim();
                if (launch.allowNetworkDebugger !== true) {
                    const start = await vscode.window.showWarningMessage("Debug the Banda build of " + launch.target + "?", {
                        modal: true,
                        detail: "This runs a real build. Older Banda binaries can listen on all network interfaces without authentication. Only continue on a trusted network."
                    }, "Debug Build");
                    if (!start) return;
                }
                return launch;
            }
        }),
        vscode.debug.registerDebugAdapterDescriptorFactory(type, {
            async createDebugAdapterDescriptor(session) {
                const folder = session.workspaceFolder;
                if (!folder || !vscode.workspace.isTrusted) throw Error("Open a trusted Bazel workspace folder.");
                const binary = await banda.bazel(folder);
                if (!binary) throw Error("Choose a working Banda executable to debug a build.");
                const adapter = new BuildDebugger(binary, folder.uri.fsPath, session.configuration.target);
                return new vscode.DebugAdapterInlineImplementation(adapter);
            }
        })
    );
}

type Handle = { thread: number; frame: Frame } | { thread: number; values: Value[] | bigint };
const steps = { next: Stepping.OVER, stepIn: Stepping.INTO, stepOut: Stepping.OUT, continue: Stepping.NONE };

class BuildDebugger implements vscode.DebugAdapter {
    private readonly messages = new vscode.EventEmitter<DAP.Event | DAP.Response>();
    readonly onDidSendMessage = this.messages.event;
    private readonly transport = new DebugTransport();
    private readonly stop = new AbortController();
    private child?: ChildProcess;
    private sequence = 0;
    private physicalRoot = "";
    private resuming = 0;
    private deferred: DebugEvent["payload"][] = [];
    private handle = 0;
    private readonly threads = new Map<number, string>();
    private readonly handles = new Map<number, Handle>();
    private readonly breakpoints = new Map<string, DAP.SourceBreakpoint[]>();
    private readonly sources = new Map<string, string>();

    constructor(private binary: string, private cwd: string, private target: string) {}

    private event(event: string, body?: unknown) {
        this.messages.fire({ type: "event", seq: ++this.sequence, event, body });
    }

    handleMessage(request: DAP.Request) {
        const { command, seq } = request;
        const reply = (success: boolean, body?: unknown, message?: string) => this.messages.fire({
            type: "response", seq: ++this.sequence, request_seq: seq, command, success, body, message
        });
        // A Skyframe worker can hit the next line before Bazel acknowledges
        // the step. Deliver the DAP response before reporting that stop.
        const resumes = Object.hasOwn(steps, command) || command === "configurationDone";
        if (resumes) ++this.resuming;
        void this.dispatch(request).then(body => {
            reply(true, body);
            if (command === "launch") this.event("initialized");
        }, error => {
            reply(false, undefined, String(error));
            if (command === "launch" || command === "configurationDone") this.cancel();
        }).finally(() => {
            if (resumes && !--this.resuming) {
                for (const payload of this.deferred.splice(0)) this.notification(payload);
            }
        });
    }

    private async launch() {
        this.physicalRoot = await realpath(this.cwd);
        const port = await availablePort();
        this.stop.signal.throwIfAborted();
        const child = this.child = spawn(this.binary, [
            "build", "--experimental_skylark_debug", "--experimental_skylark_debug_server_port=" + port,
            "--experimental_skylark_debug_reset_analysis", "--color=no", "--curses=no", this.target
        ], { cwd: this.cwd, windowsHide: true, stdio: ["ignore", "pipe", "pipe"] });
        for (const category of ["stdout", "stderr"] as const) {
            child[category].setEncoding("utf8").on("data", output => this.event("output", { output, category }));
        }
        child.once("error", error => this.event("output", { category: "stderr", output: error.message + "\n" }));
        child.once("close", code => {
            this.child = undefined;
            this.cancel();
            this.event("exited", { exitCode: code ?? 130 });
            this.event("terminated");
        });
        await this.transport.open(port, this.stop.signal, payload => this.notification(payload));
    }

    private notification(payload: DebugEvent["payload"]) {
        if (this.resuming) {
            this.deferred.push(payload);
            return;
        }
        if (payload.case === "threadPaused" && payload.value.thread) {
            const thread = payload.value.thread;
            const threadId = Number(thread.id);
            this.threads.set(threadId, thread.name);
            const reason = thread.pauseReason === PauseReason.STEPPING ? "step" :
                thread.pauseReason === PauseReason.HIT_BREAKPOINT ? "breakpoint" : "pause";
            this.event("stopped", { threadId, reason, allThreadsStopped: false,
                text: thread.conditionalBreakpointError?.message });
        } else if (payload.case === "threadContinued") {
            const threadId = Number(payload.value.threadId);
            this.threads.delete(threadId);
            for (const [id, handle] of this.handles) if (handle.thread === threadId) this.handles.delete(id);
            this.event("continued", { threadId, allThreadsContinued: false });
        } else if (payload.case === "error") {
            this.event("output", { category: "stderr", output: payload.value.message + "\n" });
        }
    }

    private reference(value: Handle) {
        this.handles.set(++this.handle, value);
        return this.handle;
    }

    private async setBreakpoints(args: DAP.SetBreakpointsArguments) {
        const source = args.source.path;
        const lines = args.breakpoints ?? [];
        if (!source || !isAbsolute(source)) return { breakpoints: lines.map(() => ({ verified: false })) };
        // Bazel compares physical paths. Keep the original VS Code URI for frames.
        const path = wirePath(await realpath(source).catch(() => source));
        this.sources.set(path, source);
        if (lines.length) this.breakpoints.set(path, lines);
        else this.breakpoints.delete(path);
        const breakpoint = [...this.breakpoints].flatMap(([file, points]) => points.map(point => ({
            condition: { case: "location" as const, value: { path: file, lineNumber: point.line } },
            expression: point.condition
        })));
        await this.transport.send({ case: "setBreakpoints", value: { breakpoint } });
        return { breakpoints: lines.map(({ line }) => ({ verified: true, line })) };
    }

    private source(file: string) {
        const original = this.sources.get(file);
        if (original) return original;
        const path = diskPath(file);
        const local = relative(this.physicalRoot, path);
        return isAbsolute(local) || local === ".." || local.startsWith(".." + sep) ? path : resolve(this.cwd, local);
    }

    private async stack(args: DAP.StackTraceArguments) {
        const thread = args.threadId;
        const frames = await this.transport.send({ case: "listFrames", value: { threadId: BigInt(thread) } });
        if (frames.case !== "listFrames") throw Error("Expected Starlark stack frames.");
        const start = args.startFrame ?? 0;
        const stackFrames = frames.value.frame.slice(start, args.levels ? start + args.levels : undefined).map(frame => {
            const loc = frame.location;
            const path = loc?.path && this.source(loc.path);
            return {
                id: this.reference({ thread, frame }), name: frame.functionName || "<toplevel>",
                source: path ? { path, name: basename(path) } : undefined,
                line: loc?.lineNumber ?? 0, column: loc?.columnNumber ?? 0
            };
        });
        return { stackFrames, totalFrames: frames.value.frame.length };
    }

    private async variables(args: DAP.VariablesArguments) {
        const handle = this.handles.get(args.variablesReference);
        if (!handle || !("values" in handle)) throw Error("Variable reference expired.");
        const { thread } = handle;
        let values = handle.values;
        if (typeof values === "bigint") {
            const reply = await this.transport.send({ case: "getChildren", value: { threadId: BigInt(thread), valueId: values } });
            if (reply.case !== "getChildren") throw Error("Expected child variables.");
            values = reply.value.children;
        }
        const start = args.start ?? 0;
        return { variables: values.slice(start, args.count ? start + args.count : undefined).map(v => ({
            name: v.label, value: v.description, type: v.type,
            variablesReference: v.hasChildren && v.id ? this.reference({ thread, values: v.id }) : 0
        })) };
    }

    private async dispatch({ command, arguments: args }: DAP.Request) {
        switch (command) {
            case "initialize": return { supportsConfigurationDoneRequest: true, supportsConditionalBreakpoints: true,
                supportsTerminateRequest: true, supportsSingleThreadExecutionRequests: true };
            case "launch": return this.launch();
            case "setBreakpoints": return this.setBreakpoints(args);
            case "setExceptionBreakpoints": return { breakpoints: [] };
            case "configurationDone":
                await this.transport.send({ case: "startDebugging", value: {} });
                return;
            case "threads": return { threads: [...this.threads].map(([id, name]) => ({ id, name })) };
            case "stackTrace": return this.stack(args);
            case "scopes": {
                const handle = this.handles.get(args.frameId);
                if (!handle || !("frame" in handle)) throw Error("Frame expired.");
                return { scopes: handle.frame.scope.map(scope => ({
                    name: scope.name, expensive: false,
                    variablesReference: this.reference({ thread: handle.thread, values: scope.binding })
                })) };
            }
            case "variables": return this.variables(args);
            case "continue": case "next": case "stepIn": case "stepOut": {
                const all = command === "continue" && !args.singleThread;
                const resume = (threadId: number, stepping: Stepping) => this.transport.send({
                    case: "continueExecution", value: { threadId: BigInt(threadId), stepping }
                });
                // Bazel clears all stepping state on a resume-all. Resume
                // other paused workers individually when DAP requests a step.
                if (!all && !args.singleThread) {
                    const others = [...this.threads.keys()].filter(id => id !== args.threadId);
                    await Promise.all(others.map(id => resume(id, Stepping.NONE)));
                }
                await resume(all ? 0 : args.threadId, steps[command]);
                return { allThreadsContinued: all };
            }
            case "pause":
                await this.transport.send({ case: "pauseThread", value: { threadId: BigInt(args.threadId) } });
                return;
            case "terminate": case "disconnect": this.cancel(); return;
            default: throw Error("Unsupported Banda debugger request: " + command);
        }
    }

    private cancel() {
        if (this.stop.signal.aborted) return;
        const child = this.child;
        if (child) {
            child.kill("SIGINT");
            const timer = setTimeout(() => child.kill("SIGKILL"), 3000);
            child.once("close", () => clearTimeout(timer));
        }
        this.stop.abort();
        this.transport.close();
    }

    dispose() {
        this.cancel();
        this.messages.dispose();
    }
}
