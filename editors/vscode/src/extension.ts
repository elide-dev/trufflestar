import * as vscode from "vscode";
import { dirname } from "node:path";
import { LanguageClient, RevealOutputChannelOn, State, TransportKind } from "vscode-languageclient/node";
import { Banda, folderForCommand } from "./banda";
import { registerBuildDebugger } from "./debugBuild";
import { checkWorkspace } from "./health";
import { registerNavigation, navigationMiddleware } from "./navigation";
import { registerTesting } from "./testing";
import { registerLenses } from "./lenses";
import { canDebug, debugFile, isStarlark, Workbench } from "./workbench";
import { findJava, serverArgs } from "./runtime";
import { inTern } from "./tern";

const { commands, window, workspace, debug } = vscode;
const config = () => workspace.getConfiguration("trufflestar");
let client: LanguageClient | undefined;
let pending = Promise.resolve();

export function activate(context: vscode.ExtensionContext) {
    const subscriptions = context.subscriptions;
    const output = window.createOutputChannel("TruffleStar", { log: true });
    subscriptions.push(output);
    const jar = context.asAbsolutePath("out/servers.jar");
    const banda = new Banda(context, output);
    const workbench = new Workbench(context);
    registerLenses(context, banda, failure);
    registerNavigation(context);
    registerTesting(context, banda);
    registerBuildDebugger(context, banda);
    let java: Promise<string> | undefined;
    const runtime = () => java ??= findJava(config().get<string>("javaHome", "")).catch(err => {
        java = undefined;
        throw err;
    });

    function failure(error: unknown) {
        const message = error instanceof Error ? error.message : String(error);
        output.appendLine(message);
        void window.showErrorMessage("TruffleStar: " + message, "Settings", "Show Output").then(choice => {
            if (choice === "Settings") return commands.executeCommand("workbench.action.openSettings", "@ext:" + context.extension.id);
            if (choice) output.show();
        });
    }

    // Serialize restarts so only one client owns document synchronization.
    function restart() {
        pending = pending.then(async () => {
            if (client) {
                const old = client;
                client = undefined;
                await old.dispose();
            }
            java = undefined;
            if (!config().get<boolean>("languageServer.enabled")) {
                workbench.setService("disabled");
                return;
            }
            workbench.setService("starting");
            const next = new LanguageClient("trufflestar", "TruffleStar", {
                command: await runtime(), args: serverArgs(jar, "lsp"),
                transport: TransportKind.stdio, options: { cwd: context.extensionPath }
            }, {
                middleware: navigationMiddleware,
                documentSelector: [
                    { language: "starlark", scheme: "file" }, { language: "starlark", scheme: "untitled" },
                    { language: "bazel", scheme: "file" }
                ],
                outputChannel: output, revealOutputChannelOn: RevealOutputChannelOn.Never
            });
            next.onDidChangeState(({ newState }) => {
                if (client !== next) return;
                workbench.setService(newState === State.Running ? "ready" :
                    newState === State.Starting ? "starting" : "stopped");
            });
            try {
                await next.start();
                client = next;
                workbench.setService("ready");
                output.appendLine("TruffleStar language server ready.");
            } catch (err) {
                await next.dispose();
                throw err;
            }
        }).catch(err => {
            workbench.setService("failed");
            failure(err);
        });
        return pending;
    }

    subscriptions.push(
        workspace.onDidChangeConfiguration(event => {
            if (event.affectsConfiguration("trufflestar.javaHome") ||
                event.affectsConfiguration("trufflestar.languageServer.enabled")) void restart();
        }),
        debug.registerDebugAdapterDescriptorFactory("trufflestar", {
            async createDebugAdapterDescriptor() {
                return new vscode.DebugAdapterExecutable(await runtime(), serverArgs(jar, "dap"), { cwd: context.extensionPath });
            }
        }),
        debug.registerDebugConfigurationProvider("trufflestar", {
            resolveDebugConfiguration(folder, launch) {
                const document = window.activeTextEditor?.document;
                launch.type ??= "trufflestar";
                launch.name ??= "TruffleStar: Current file";
                launch.request ??= "launch";
                if (!launch.program && document?.uri.scheme === "file") launch.program = document.uri.fsPath;
                if (!launch.program) {
                    void window.showErrorMessage("Open a saved Starlark or BUILD file to debug.");
                    return undefined;
                }
                launch.cwd ??= folder?.uri.fsPath;
                return launch;
            },
            resolveDebugConfigurationWithSubstitutedVariables(_folder, launch) {
                if (!debugFile.test(launch.program)) {
                    void window.showErrorMessage("Choose a .star, .bzl, BUILD or BUILD.bazel file to debug.");
                    return undefined;
                }
                launch.cwd ??= dirname(launch.program);
                return launch;
            }
        })
    );

    const actions = ["setup", "checkWorkspace", "debugBazel", "restart", "output", "settings", "debug", "selectBanda", "configureBazel",
        "mcp", "build", "test", "tern", "ternBuild"];
    for (const id of actions) {
        subscriptions.push(commands.registerCommand("trufflestar." + id, async () => {
            try {
                if (id === "setup") return await workbench.pick(folder => banda.mcpRegistered(folder));
                if (id === "checkWorkspace") {
                    if (!workspace.workspaceFolders?.length) throw Error("Open a Bazel workspace folder first.");
                    const folder = await folderForCommand();
                    if (folder) return await checkWorkspace(folder, banda);
                    return;
                }
                if (id === "output") return output.show();
                if (id === "settings") {
                    return await commands.executeCommand("workbench.action.openSettings", "@ext:" + context.extension.id);
                } else if (id === "debug") {
                    const doc = window.activeTextEditor?.document;
                    if (!doc || !canDebug(doc)) {
                        throw Error("Open a saved .star, .bzl, BUILD or BUILD.bazel file.");
                    }
                    if (doc.isDirty && !await doc.save()) return;
                    return await debug.startDebugging(workspace.getWorkspaceFolder(doc.uri), {
                        name: "TruffleStar: Current file", type: "trufflestar", request: "launch", program: doc.uri.fsPath
                    });
                } else if (id === "restart") await restart();
                else await banda.command(id);
            } catch (error) { failure(error); }
        }));
    }
    if (inTern(process.env) && config().get("tern.offerSetup")) {
        void banda.setupTern(true).catch(err => output.appendLine(String(err)));
    }
    if (workspace.textDocuments.some(isStarlark)) {
        void restart();
    } else {
        const lazy = workspace.onDidOpenTextDocument(doc => {
            if (!isStarlark(doc)) return;
            lazy.dispose();
            if (!client) void restart();
        });
        subscriptions.push(lazy);
    }
}

export async function deactivate() {
    await pending;
    await client?.dispose();
    client = undefined;
}
