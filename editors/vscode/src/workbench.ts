import * as vscode from "vscode";
import { basename } from "node:path";

type Service = "idle" | "starting" | "ready" | "disabled" | "stopped" | "failed";
const services: Record<Service, [string, string]> = {
    idle: ["star-full", "Waiting for a Starlark file"],
    starting: ["sync~spin", "Language server starting"],
    ready: ["star-full", "Language server ready"],
    disabled: ["circle-slash", "Language server disabled"],
    stopped: ["warning", "Language server stopped"],
    failed: ["warning", "Language server failed to start"]
};

export function canDebug(document?: vscode.TextDocument) {
    return document?.uri.scheme === "file" && debugFile.test(document.uri.fsPath);
}
export const debugFile = /(?:^|[/\\])BUILD(?:\.bazel)?$|\.(?:star|bzl)$/;
export const isStarlark = (doc: vscode.TextDocument) => ["starlark", "bazel"].includes(doc.languageId);

type Action = vscode.QuickPickItem & { command?: string };

export class Workbench {
    private state: Service = "idle";
    private readonly item = vscode.window.createStatusBarItem("trufflestar.status", vscode.StatusBarAlignment.Right, 25);

    constructor(context: vscode.ExtensionContext) {
        this.item.name = "TruffleStar";
        this.item.command = "trufflestar.setup";
        context.subscriptions.push(this.item, vscode.window.onDidChangeActiveTextEditor(() => this.render()));
        this.render();
    }

    setService(state: Service) {
        this.state = state;
        this.render();
    }

    private render() {
        const doc = vscode.window.activeTextEditor?.document;
        if (!doc || !isStarlark(doc)) {
            this.item.hide();
            return;
        }
        const [icon, message] = services[this.state];
        this.item.text = "$(" + icon + ") TruffleStar";
        this.item.tooltip = message + "\nOpen TruffleStar actions and settings";
        this.item.accessibilityInformation = { label: "TruffleStar. " + message + ". Open actions.", role: "button" };
        this.item.show();
    }

    async pick(mcpRegistered: (folder: vscode.WorkspaceFolder) => Promise<boolean>) {
        const { workspace, window } = vscode;
        const doc = window.activeTextEditor?.document;
        const folder = (doc && workspace.getWorkspaceFolder(doc.uri)) ??
            (workspace.workspaceFolders?.length === 1 ? workspace.workspaceFolders[0] : undefined);
        const items: Action[] = [];
        const group = (label: string) => items.push({ label, kind: vscode.QuickPickItemKind.Separator });
        const add = (command: string, icon: string, label: string, description?: string) =>
            items.push({ command, label: "$(" + icon + ") " + label, description });

        if (workspace.workspaceFolders?.length) add("checkWorkspace", "checklist", "Check Workspace…", "Toolchains and integrations");
        group("Editor");
        if (doc && canDebug(doc)) add("debug", "debug-alt", "Debug Current File", basename(doc.fileName));
        const message = services[this.state][1].replace("Language server ", "");
        if (this.state === "disabled") add("settings", "settings-gear", "Language Server Settings", message);
        else add("restart", "refresh", "Restart Language Server", message);
        add("output", "output", "Show Output");
        if (workspace.workspaceFolders?.length) {
            group("Banda");
            add("build", "tools", "Build Target…");
            add("test", "beaker", "Test Target…");
            add("debugBazel", "debug-alt", "Debug Build…", "BUILD and .bzl breakpoints");
            add("ternBuild", "terminal", "Build in Tern…");
            group("Connections");
            add("selectBanda", "file-symlink-file", "Select Banda Executable…", "bazel or banda");
            add("configureBazel", "extensions", "Configure Bazel Extension…");
            const mcp = !folder ? "Toggle Banda MCP…" :
                await mcpRegistered(folder) ? "Remove Banda MCP" : "Enable Banda MCP…";
            add("mcp", "plug", mcp);
        }
        add("tern", "terminal", "Set Up Bazel in Tern…");
        if (this.state !== "disabled") {
            group("Preferences");
            add("settings", "settings-gear", "TruffleStar Settings");
        }
        const choice = await window.showQuickPick(items, {
            title: folder ? "TruffleStar   ·   " + folder.name : "TruffleStar",
            placeHolder: "Find an action", matchOnDescription: true
        });
        if (choice?.command) return vscode.commands.executeCommand("trufflestar." + choice.command);
    }
}
