import * as vscode from "vscode";
import { realpath } from "node:fs/promises";
import { isAbsolute, relative, resolve, sep } from "node:path";
import { BuildEvent, EventWatch, watchBuildEvents } from "./bep";

type Launch = (args: string[]) => Thenable<vscode.TaskExecution>;

// A newer task owns the folder's Problems. Older tasks keep their private
// event streams until exit so starting a task cannot interrupt another build.
export class BuildProblems {
    private readonly problems = vscode.languages.createDiagnosticCollection("banda");
    private readonly folders = new Map<string, Map<string, vscode.Diagnostic[]>>();
    private readonly pending = new Set<() => Promise<void>>();

    constructor(private output: vscode.OutputChannel) {}

    clear(folder: vscode.WorkspaceFolder) {
        const cwd = folder.uri.fsPath;
        for (const path of this.folders.get(cwd)?.keys() ?? []) this.problems.delete(vscode.Uri.file(path));
        this.folders.delete(cwd);
    }

    async run(folder: vscode.WorkspaceFolder, launch: Launch) {
        const cwd = folder.uri.fsPath;
        const base = await realpath(cwd).catch(() => cwd);
        const files = new Map<string, vscode.Diagnostic[]>();
        const seen = new Set<string>();
        const accept = (event: BuildEvent) => {
            if (event.type !== "diagnostic" || this.folders.get(cwd) !== files ||
                seen.size >= 250 || event.file.includes("\0")) return;
            const part = [cwd, base].map(root => relative(root, resolve(root, event.file)))
                .find(p => p && p !== ".." && !p.startsWith(".." + sep) && !isAbsolute(p));
            if (!part) return;
            const path = resolve(cwd, part);
            const key = JSON.stringify([path, event.line, event.column, event.message, event.warning]);
            if (seen.has(key)) return;
            seen.add(key);
            const line = event.line - 1, col = event.column - 1;
            const item = new vscode.Diagnostic(new vscode.Range(line, col, line, col + 1), event.message,
                event.warning ? vscode.DiagnosticSeverity.Warning : vscode.DiagnosticSeverity.Error);
            item.source = "Banda";
            const list = files.get(path) ?? [];
            list.push(item);
            files.set(path, list);
            this.problems.set(vscode.Uri.file(path), list);
        };
        const failure = (error: unknown) => this.output.appendLine("Banda build events: " + String(error));
        let watch: EventWatch;
        try {
            watch = await watchBuildEvents(accept, cwd);
        } catch (error) {
            failure(error);
            return launch([]);
        }
        this.clear(folder);
        this.folders.set(cwd, files);
        if (!watch.args.length) return launch([]);
        // Subscribe before launching, even for a task that exits immediately.
        const execution = Promise.resolve().then(() => launch(watch.args));
        const listener = vscode.tasks.onDidEndTask(event => {
            void execution.then(active => {
                if (active === event.execution) return finish();
            }, () => {});
        });
        const finish = async () => {
            listener.dispose();
            this.pending.delete(finish);
            await watch.stop().catch(failure);
        };
        this.pending.add(finish);
        try {
            return await execution;
        } catch (error) {
            await finish();
            throw error;
        }
    }

    dispose() {
        this.folders.clear();
        this.problems.dispose();
        for (const finish of this.pending) void finish();
    }
}
