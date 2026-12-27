import * as vscode from "vscode";
import { basename, dirname } from "node:path";
import { Banda } from "./banda";
import { packagePrefix } from "./runtime";
import { targets } from "./targets";

const { workspace } = vscode;
const command = "trufflestar.target";
type Action = "build" | "test" | "copy";

function enabled(uri: vscode.Uri) {
    const mode = workspace.getConfiguration("trufflestar", uri).get<string>("targetCodeLens", "auto");
    if (mode !== "auto") return mode === "always";
    if (!vscode.extensions.getExtension("bazelbuild.vscode-bazel")) return true;
    const bazel = workspace.getConfiguration("bazel", uri);
    // The official extension still reads its deprecated key when no newer value exists.
    const current = bazel.inspect<boolean>("codeLens.enable");
    const legacy = bazel.inspect<boolean>("enableCodeLens");
    return !(current?.workspaceFolderValue ?? legacy?.workspaceFolderValue ??
        current?.workspaceValue ?? legacy?.workspaceValue ?? current?.globalValue ?? legacy?.globalValue ??
        current?.defaultValue ?? legacy?.defaultValue ?? true);
}

function buildFile(doc: vscode.TextDocument) {
    if (!workspace.isTrusted || doc.uri.scheme !== "file" ||
        !["BUILD", "BUILD.bazel"].includes(basename(doc.fileName)) || !enabled(doc.uri)) return;
    const folder = workspace.getWorkspaceFolder(doc.uri);
    if (!folder) return;
    const prefix = packagePrefix(folder.uri.fsPath, dirname(doc.fileName));
    if (prefix) return { folder, prefix };
}

export function registerLenses(context: vscode.ExtensionContext, banda: Banda, failure: (err: unknown) => void) {
    const changed = new vscode.EventEmitter<void>();
    context.subscriptions.push(
        changed,
        workspace.onDidChangeConfiguration(e => {
            if (e.affectsConfiguration("trufflestar.targetCodeLens") || e.affectsConfiguration("bazel.codeLens.enable")
                || e.affectsConfiguration("bazel.enableCodeLens")) changed.fire();
        }),
        vscode.languages.registerCodeLensProvider({ scheme: "file", pattern: "**/{BUILD,BUILD.bazel}" }, {
            onDidChangeCodeLenses: changed.event,
            provideCodeLenses(doc, token) {
                const pkg = buildFile(doc);
                if (!pkg || token.isCancellationRequested) return [];
                const result: vscode.CodeLens[] = [];
                for (const target of targets(doc.getText())) {
                    const label = pkg.prefix + target.name;
                    const start = new vscode.Position(target.line, target.character);
                    const range = new vscode.Range(start, start);
                    const add = (action: Action, title: string, tooltip: string) =>
                        result.push(new vscode.CodeLens(range, {
                            command, title, tooltip: tooltip + " " + label,
                            arguments: [doc.uri, doc.version, target.line, target.character, target.name, action]
                        }));
                    add("build", "$(tools)\u2002Build", "Build");
                    if (target.test) add("test", "$(beaker)\u2002Test", "Test");
                    add("copy", "$(copy)\u2002Copy label", "Copy");
                }
                return result;
            }
        }),
        vscode.commands.registerCommand(command, async (uri: vscode.Uri, version: number, line: number, character: number, name: string, action: Action) => {
            try {
                // Recompute from the chosen document, never from the active tab or a supplied command line.
                const doc = workspace.textDocuments.find(d => d.uri.toString() === uri.toString());
                if (!doc || doc.version !== version) return;
                const pkg = buildFile(doc);
                if (!pkg) return;
                const target = targets(doc.getText()).find(t => t.line === line && t.character === character && t.name === name);
                if (!target) return;
                const label = pkg.prefix + target.name;
                if (action === "copy") {
                    await vscode.env.clipboard.writeText(label);
                    vscode.window.setStatusBarMessage("Copied " + label, 2000);
                    return;
                }
                if (action !== "build" && !(action === "test" && target.test)) return;
                if (doc.isDirty && !await doc.save()) return;
                if (doc.version !== version && !targets(doc.getText()).some(t => t.name === target.name && t.rule === target.rule)) return;
                await banda.runTarget(pkg.folder, action, label);
            } catch (err) { failure(err); }
        })
    );
}
