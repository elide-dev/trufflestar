import * as vscode from "vscode";
import { access } from "node:fs/promises";
import { dirname, join } from "node:path";
import { bandaCandidates, defaultTarget, execute, findTern, verifyBanda } from "./runtime";
import * as tern from "./tern";

type Folder = vscode.WorkspaceFolder;
const { window, workspace, commands } = vscode;
const bazelId = "bazelbuild.vscode-bazel";

async function folderForCommand() {
    const current = window.activeTextEditor?.document.uri;
    return (current && workspace.getWorkspaceFolder(current)) ??
        (workspace.workspaceFolders?.length === 1 ? workspace.workspaceFolders[0] :
            workspace.workspaceFolders?.length ? await window.showWorkspaceFolderPick() : undefined);
}

export class Banda {
    private readonly changed = new vscode.EventEmitter<void>();
    private readonly state: vscode.Memento;
    private readonly output: vscode.OutputChannel;

    constructor(context: vscode.ExtensionContext, output: vscode.OutputChannel) {
        this.state = context.workspaceState;
        this.output = output;
        context.subscriptions.push(
            this.changed,
            workspace.onDidChangeWorkspaceFolders(() => this.changed.fire()),
            workspace.onDidChangeConfiguration(event => {
                if (event.affectsConfiguration("trufflestar.bandaPath") ||
                    event.affectsConfiguration("bazel.executable")) this.changed.fire();
            }),
            vscode.lm.registerMcpServerDefinitionProvider("trufflestar.banda", {
                onDidChangeMcpServerDefinitions: this.changed.event,
                provideMcpServerDefinitions: () => this.definitions(),
                resolveMcpServerDefinition: async server => {
                    if (!("cwd" in server) || !server.cwd || !workspace.isTrusted) return;
                    const folder = workspace.getWorkspaceFolder(server.cwd);
                    if (folder && this.state.get("mcp:" + folder.uri.toString()) === server.command &&
                        (await this.candidates(folder)).includes(server.command)) {
                        await this.supportsMcp(server.command, server.cwd.fsPath);
                        return server;
                    }
                }
            })
        );
    }

    private async candidates(folder: Folder) {
        const selected = workspace.getConfiguration("trufflestar", folder.uri).get<string>("bandaPath") ||
            this.state.get<string>("binary:" + folder.uri.toString());
        if (selected) return [selected];
        const bazel = workspace.getConfiguration("bazel", folder.uri).get<string>("executable") || "bazel";
        return bandaCandidates(bazel, (workspace.workspaceFolders ?? []).map(f => f.uri.fsPath));
    }

    private async choose(folder: Folder) {
        const configured = workspace.getConfiguration("trufflestar", folder.uri).get<string>("bandaPath");
        if (configured) {
            await commands.executeCommand("workbench.action.openSettings", "trufflestar.bandaPath");
            return;
        }
        const picked = await window.showOpenDialog({
            canSelectMany: false, canSelectFiles: true, canSelectFolders: false,
            title: "Select Banda (bazel or banda)", openLabel: "Use Banda"
        });
        if (!picked?.length) return;
        const path = picked[0].fsPath;
        const version = await verifyBanda(path, folder.uri.fsPath);
        await this.state.update("binary:" + folder.uri.toString(), path);
        this.changed.fire();
        void window.showInformationMessage("Using Banda " + version + " for " + folder.name + ".");
        return path;
    }

    private async binary(folder: Folder) {
        for (const path of await this.candidates(folder)) {
            try {
                await verifyBanda(path, folder.uri.fsPath);
                return path;
            } catch (err) {
                this.output.appendLine(String(err));
            }
        }
        const action = await window.showWarningMessage(
            "No working Banda executable was found for " + folder.name + ".", "Select Banda", "Installation guide"
        );
        if (action === "Select Banda") return this.choose(folder);
        if (action === "Installation guide") await vscode.env.openExternal(vscode.Uri.parse("https://github.com/elide-dev/banda#readme"));
    }

    private async supportsMcp(path: string, cwd: string) {
        const version = await verifyBanda(path, cwd);
        if (Number(version.split(".").at(-1)) < 7) throw Error("Banda MCP requires Preview 7 or newer.");
        const { stdout } = await execute(path, ["mcp", "--help"], cwd);
        if (!stdout.includes("MCP")) throw Error("This Banda build does not offer the MCP command.");
    }

    // Remember the approved absolute path, never transfer approval to a replacement setting.
    private async definitions() {
        const definitions: vscode.McpStdioServerDefinition[] = [];
        for (const folder of workspace.workspaceFolders ?? []) {
            const path = this.state.get<string>("mcp:" + folder.uri.toString());
            if (!workspace.isTrusted || !path || !(await this.candidates(folder)).includes(path)) continue;
            const server = new vscode.McpStdioServerDefinition("Banda · " + folder.name, path, ["mcp"]);
            server.cwd = folder.uri;
            definitions.push(server);
        }
        return definitions;
    }

    async mcpRegistered(folder: Folder) {
        const path = this.state.get<string>("mcp:" + folder.uri.toString());
        return !!path && (await this.candidates(folder)).includes(path);
    }

    private async toggleMcp(folder: Folder) {
        const key = "mcp:" + folder.uri.toString();
        if (await this.mcpRegistered(folder)) {
            await this.state.update(key, undefined);
            this.changed.fire();
            void window.showInformationMessage("Banda MCP registration removed for " + folder.name + ".");
            return;
        }
        const path = await this.binary(folder);
        if (!path) return;
        await this.supportsMcp(path, folder.uri.fsPath);
        const choice = await window.showWarningMessage(
            "Enable Banda MCP for " + folder.name + "?",
            { modal: true, detail: path + " mcp\n\nBazel tools can execute workspace code, run tests, access the network and write files as you." },
            "Enable MCP"
        );
        if (!choice) return;
        await this.state.update(key, path);
        this.changed.fire();
        void window.showInformationMessage("Banda is available in MCP: List Servers.");
    }

    private async configureBazel(folder: Folder) {
        if (!vscode.extensions.getExtension(bazelId)) {
            await commands.executeCommand("extension.open", bazelId);
            return;
        }
        const path = await this.binary(folder);
        if (!path) return;
        const config = workspace.getConfiguration("bazel", folder.uri);
        const multi = !!workspace.workspaceFile;
        const target = multi ? vscode.ConfigurationTarget.WorkspaceFolder : vscode.ConfigurationTarget.Workspace;
        const options = ["Use Banda"];
        const dual = "Use Banda and TruffleStar Language Support";
        if (!multi && !config.get("lsp.command") && config.get("languageSupport.enable") &&
            workspace.getConfiguration("trufflestar").get("languageServer.enabled")) options.push(dual);
        const choice = await window.showInformationMessage("Configure the Bazel extension in " + folder.name + "?", {
            modal: true, detail: "This writes bazel.executable in the folder’s .vscode/settings.json. The path may be visible to collaborators.\n\n" +
                String(config.get("executable")) + " → " + path + (options.length > 1 ?
                    "\n\nChoosing TruffleStar language support also disables Bazel’s built-in completion and navigation to avoid duplicates." : "")
        }, ...options);
        if (!choice) return;
        await config.update("executable", path, target);
        if (choice === dual) await config.update("languageSupport.enable", false, target);
        void window.showInformationMessage("Bazel is configured for Banda. Reload to restart its services.", "Reload Window")
            .then(action => { if (action) return commands.executeCommand("workbench.action.reloadWindow"); });
    }

    async setupTern(offer = false, quiet = false) {
        const cli = await findTern();
        let plugin = await tern.installed(cli);
        if (!plugin) {
            if (offer) {
                if (this.state.get("ternOffered")) return;
                await this.state.update("ternOffered", true);
            }
            const choice = await window.showInformationMessage(
                "Install the Bazel dashboard in Tern?",
                { modal: !offer, detail: offer ? undefined : "Download and verify bazel-tern " + tern.version +
                    " from sgammon/bazel-tern, then install it with the Tern CLI. This applies to new Tern tabs." },
                "Install bazel-tern " + tern.version
            );
            if (!choice) return;
            await tern.nodeForTern();
            await window.withProgress({ location: vscode.ProgressLocation.Notification, title: "Installing bazel-tern" },
                () => tern.install(cli));
            plugin = await tern.installed(cli);
        } else if (offer) {
            this.output.appendLine("Tern Bazel plugin " + plugin.version + " (" + plugin.status + ")");
            return;
        }
        if (plugin?.status !== "ready") throw Error("Check the existing Bazel plugin with tern plugin list. No existing plugin was replaced.");
        await tern.nodeForTern();
        if (!quiet) void window.showInformationMessage("Tern Bazel " + plugin.version + " is ready. Use a new Tern tab for the dashboard.");
        return cli;
    }

    async command(id: string) {
        if (!workspace.isTrusted) throw Error("Trust this workspace before running Banda commands.");
        if (id === "tern") return this.setupTern();
        if (!workspace.workspaceFolders?.length) throw Error("Open a Bazel workspace folder first.");
        const folder = await folderForCommand();
        if (!folder) return;
        if (id === "selectBanda") return this.choose(folder);
        if (id === "configureBazel") return this.configureBazel(folder);
        if (id === "mcp") return this.toggleMcp(folder);
        const path = await this.binary(folder);
        if (!path) return;
        const cwd = folder.uri.fsPath;
        const file = window.activeTextEditor?.document.uri.fsPath;
        const directory = file ? dirname(file) : cwd;
        let suggestion = "//...";
        for (const name of ["BUILD.bazel", "BUILD"]) {
            try {
                await access(join(directory, name));
                suggestion = defaultTarget(cwd, directory);
                break;
            } catch { /* No package marker here. */ }
        }
        const cmd = id === "test" ? "test" : "build";
        const target = await window.showInputBox({
            title: "Banda " + cmd, prompt: "One Bazel target or pattern", value: suggestion,
            validateInput: value => !value.trim() || /[\r\n\0]/.test(value) || value.trim().startsWith("-")
                ? "Enter a target, for example //app:all." : undefined
        });
        if (!target) return;
        if (id === "ternBuild") {
            const cli = await this.setupTern(false, true);
            if (!cli) return;
            return execute(cli, ["new", "tab", "--cwd", cwd, "--keep-open", "--",
                await tern.nodeForTern(), await tern.dispatcher(cli), path, cmd, target.trim()]);
        }
        return this.task(folder, path, cmd, target.trim());
    }

    async runTarget(folder: Folder, cmd: "build" | "test", label: string) {
        if (!workspace.isTrusted) return;
        const path = await this.binary(folder);
        if (path) return this.task(folder, path, cmd, label);
    }

    private task(folder: Folder, path: string, cmd: "build" | "test", target: string) {
        const cwd = folder.uri.fsPath;
        const task = new vscode.Task({ type: "trufflestar", command: cmd, target }, folder,
            cmd + " " + target, "Banda", new vscode.ProcessExecution(path, [cmd, target], { cwd }));
        task.group = cmd === "test" ? vscode.TaskGroup.Test : vscode.TaskGroup.Build;
        return vscode.tasks.executeTask(task);
    }
}
