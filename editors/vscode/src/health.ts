import * as vscode from "vscode";
import type { Banda } from "./banda";
import { findJava, findTern } from "./runtime";
import { installed, nodeForTern } from "./tern";

type Folder = vscode.WorkspaceFolder;
type Check = vscode.QuickPickItem & {
    action?: "selectBanda" | "configureBazel" | "tern" | "mcp";
    setting?: string;
};
const { workspace, window } = vscode;

async function rootMarker(folder: Folder) {
    for (const name of ["MODULE.bazel", "REPO.bazel", "WORKSPACE.bazel", "WORKSPACE"]) {
        try {
            const info = await workspace.fs.stat(vscode.Uri.joinPath(folder.uri, name));
            if (info.type & vscode.FileType.File) return name;
        } catch (error) {
            if ((error as vscode.FileSystemError).code !== "FileNotFound") throw error;
        }
    }
}

async function bazelVersion(folder: Folder) {
    const uri = vscode.Uri.joinPath(folder.uri, ".bazelversion");
    try {
        const info = await workspace.fs.stat(uri);
        if (!(info.type & vscode.FileType.File) || info.size > 4096) throw Error("Invalid .bazelversion");
        const line = Buffer.from(await workspace.fs.readFile(uri)).toString("utf8").split(/\r?\n/, 1)[0].trim();
        if (!line) throw Error("Empty .bazelversion");
        return line;
    } catch (error) {
        if ((error as vscode.FileSystemError).code !== "FileNotFound") throw error;
    }
}

function versionCheck(pin: PromiseSettledResult<string | undefined>, version?: string): Check {
    if (pin.status === "rejected") return { label: "$(warning) .bazelversion", description: "Check the file contents and permissions" };
    if (!pin.value) return { label: "$(info) .bazelversion", description: "No workspace pin" };
    const label = ".bazelversion   " + pin.value;
    if (!version || !/^\d+\.\d+\.\d+(?:rc\d+)?(?:-trufflestar\.\d+)?$/.test(pin.value)) {
        return { label: "$(info) " + label, description: "No direct version comparison" };
    }
    if (pin.value === version) return { label: "$(check) " + label, description: "Exact match" };
    if (pin.value === version.split("-trufflestar.")[0]) {
        return { label: "$(check) " + label, description: "Matches Banda’s Bazel base" };
    }
    return { label: "$(warning) " + label, description: "Differs from " + version,
        detail: "Select another Banda executable…", action: "selectBanda" };
}

function bazelExtension(folder: Folder, languageServer: boolean): Check {
    const extension = vscode.extensions.getExtension("bazelbuild.vscode-bazel");
    if (!extension) return { label: "$(info) Bazel extension", description: "Optional",
        detail: "View the official extension…", action: "configureBazel" };
    const config = workspace.getConfiguration("bazel", folder.uri);
    // The official extension honors legacy settings at each scope.
    const current = config.inspect<boolean>("languageSupport.enable");
    const legacy = config.inspect<boolean>("enableLanguageSupport");
    const enabled = current?.workspaceFolderValue ?? legacy?.workspaceFolderValue ??
        current?.workspaceValue ?? legacy?.workspaceValue ?? current?.globalValue ?? legacy?.globalValue ??
        current?.defaultValue ?? legacy?.defaultValue ?? true;
    if (languageServer && enabled) {
        const external = !!config.get("lsp.command");
        return { label: "$(warning) Bazel extension", description: "Two language providers enabled",
            detail: external ? "Review the external Bazel language server…" : "Review Bazel language support…",
            setting: external ? "bazel.lsp.command" : "bazel.languageSupport.enable" };
    }
    return { label: "$(check) Bazel extension", description: "Installed",
        detail: "Configure the extension to use Banda…", action: "configureBazel" };
}

async function inspect(folder: Folder, banda: Banda): Promise<Check[]> {
    const config = workspace.getConfiguration("trufflestar");
    const [marker, pin, tool, java, registered, cli, node] = await Promise.allSettled([
        rootMarker(folder), bazelVersion(folder), banda.verified(folder),
        findJava(config.get<string>("javaHome", "")), banda.mcpRegistered(folder), findTern(), nodeForTern()
    ]);
    const binary = tool.status === "fulfilled" ? tool.value : undefined;
    const checks: Check[] = [
        marker.status === "fulfilled" && marker.value
            ? { label: "$(check) Workspace root", description: marker.value, detail: folder.uri.fsPath }
            : { label: "$(warning) Workspace root", description: marker.status === "rejected" ?
                "Cannot read root markers" : "Open a folder containing MODULE.bazel, REPO.bazel or WORKSPACE" },
        binary ? { label: "$(check) Banda", description: binary.version, detail: binary.path + "   ·   Select another…", action: "selectBanda" }
            : { label: "$(warning) Banda", description: "No verified executable", detail: "Select Banda…", action: "selectBanda" },
        versionCheck(pin, binary?.version),
        java.status === "fulfilled"
            ? { label: "$(check) Java 25+", description: java.value, detail: "Review Java home…", setting: "trufflestar.javaHome" }
            : { label: "$(warning) Java 25+", description: "Required for the language server and standalone debugger",
                detail: "Install a JDK or set Java home…", setting: "trufflestar.javaHome" },
        bazelExtension(folder, config.get("languageServer.enabled", true))
    ];
    const eligible = binary && Number(binary.version.split(".").at(-1)) >= 7;
    if (registered.status === "rejected") {
        checks.push({ label: "$(warning) Banda MCP", description: "Could not check registration" });
    } else if (registered.value) {
        checks.push({ label: (eligible ? "$(check)" : "$(warning)") + " Banda MCP", description: "Registered",
            detail: (eligible ? "" : "Requires Banda Preview 7 or newer. ") + "Remove this folder’s registration", action: "mcp" });
    } else {
        checks.push(eligible ? { label: "$(info) Banda MCP", description: "Not registered",
            detail: "Check support and enable for this folder…", action: "mcp" }
            : { label: "$(info) Banda MCP", description: "Requires Banda Preview 7 or newer" });
    }
    if (cli.status === "fulfilled") {
        try {
            const plugin = await installed(cli.value);
            checks.push(plugin ? { label: (plugin.status === "ready" ? "$(check)" : "$(warning)") + " Bazel in Tern",
                description: plugin.version + " · " + plugin.status, detail: cli.value }
                : { label: "$(info) Bazel in Tern", description: "Optional plugin missing",
                    detail: "Set up Bazel in Tern…", action: "tern" });
        } catch {
            checks.push({ label: "$(warning) Bazel in Tern", description: "Check tern plugin list" });
        }
    } else {
        checks.push({ label: "$(info) Bazel in Tern", description: "Optional Tern CLI unavailable" });
    }
    checks.push(node.status === "fulfilled" ? { label: "$(check) Node.js 22+", description: node.value } :
        { label: "$(info) Node.js 22+", description: "Needed on PATH for Tern only" });
    return checks;
}

/** Explicit user command only. A version manager may run a wrapper when resolving Banda. */
export async function checkWorkspace(folder: Folder, banda: Banda) {
    if (!workspace.isTrusted || folder.uri.scheme !== "file") throw Error("Open a trusted local workspace first.");
    const checks = await window.withProgress({ location: vscode.ProgressLocation.Window, title: "Checking " + folder.name },
        () => inspect(folder, banda));
    const choice = await window.showQuickPick(checks, {
        title: "TruffleStar   ·   " + folder.name,
        placeHolder: "Review workspace checks and choose an action", matchOnDescription: true, matchOnDetail: true
    });
    if (!workspace.isTrusted) return;
    if (choice?.action) await banda.command(choice.action, folder);
    if (choice?.setting) await vscode.commands.executeCommand("workbench.action.openSettings", choice.setting);
}
