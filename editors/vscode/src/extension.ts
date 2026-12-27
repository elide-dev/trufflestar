import * as vscode from "vscode";
import { dirname } from "node:path";
import { LanguageClient, RevealOutputChannelOn, TransportKind } from "vscode-languageclient/node";
import { Banda } from "./banda";
import { findJava, serverArgs } from "./runtime";
import { inTern } from "./tern";

const { commands, window, workspace, debug } = vscode;
const config = () => workspace.getConfiguration("trufflestar");
const supported = /(?:^|[/\\])BUILD(?:\.bazel)?$|\.(?:star|bzl)$/;
let client: LanguageClient | undefined;
let pending = Promise.resolve();

export function activate(context: vscode.ExtensionContext) {
    const subscriptions = context.subscriptions;
    const output = window.createOutputChannel("TruffleStar", { log: true });
    subscriptions.push(output);
    const jar = context.asAbsolutePath("out/servers.jar");
    const banda = new Banda(context, output);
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
            if (!config().get<boolean>("languageServer.enabled")) return;
            const next = new LanguageClient("trufflestar", "TruffleStar", {
                command: await runtime(), args: serverArgs(jar, "lsp"),
                transport: TransportKind.stdio, options: { cwd: context.extensionPath }
            }, {
                documentSelector: [
                    { language: "starlark", scheme: "file" }, { language: "starlark", scheme: "untitled" },
                    { language: "bazel", scheme: "file" }
                ],
                outputChannel: output, revealOutputChannelOn: RevealOutputChannelOn.Never
            });
            try {
                await next.start();
                client = next;
                output.appendLine("TruffleStar language server ready.");
            } catch (err) {
                await next.dispose();
                throw err;
            }
        }).catch(failure);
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
                if (!supported.test(launch.program)) {
                    void window.showErrorMessage("Choose a .star, .bzl, BUILD or BUILD.bazel file to debug.");
                    return undefined;
                }
                launch.cwd ??= dirname(launch.program);
                return launch;
            }
        })
    );

    const actions = new Map<string, string>([
        ["debug", "Debug Current File"], ["restart", "Restart Language Server"],
        ["selectBanda", "Select Banda Executable"], ["configureBazel", "Use Banda with the Bazel Extension"],
        ["mcp", "Toggle Banda MCP for This Folder"], ["build", "Build Target with Banda"],
        ["test", "Test Target with Banda"], ["tern", "Set Up Bazel in Tern"], ["ternBuild", "Build Target in Tern"]
    ]);
    for (const id of [...actions.keys(), "setup"]) {
        subscriptions.push(commands.registerCommand("trufflestar." + id, async () => {
            try {
                if (id === "setup") {
                    const choice = await window.showQuickPick([...actions].map(([command, label]) => ({ command, label })), {
                        title: "TruffleStar", placeHolder: "Edit and debug Starlark or connect optional build tools"
                    });
                    if (choice) await commands.executeCommand("trufflestar." + choice.command);
                } else if (id === "debug") {
                    const doc = window.activeTextEditor?.document;
                    if (!doc || doc.uri.scheme !== "file" || !supported.test(doc.uri.fsPath)) {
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
    const isStarlark = (doc: vscode.TextDocument) => ["starlark", "bazel"].includes(doc.languageId);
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
