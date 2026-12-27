import * as vscode from "vscode";
import { spawn } from "node:child_process";
import { basename, dirname } from "node:path";
import type { Banda } from "./banda";
import { watchBuildEvents, type BuildEvent } from "./bep";
import { packagePrefix } from "./runtime";
import { targets } from "./targets";

const { workspace } = vscode;
const pattern = "**/{BUILD,BUILD.bazel}";
type Item = vscode.TestItem;
type Token = vscode.CancellationToken;

function buildFile(uri: vscode.Uri) {
    if (!workspace.isTrusted || uri.scheme !== "file" ||
        !["BUILD", "BUILD.bazel"].includes(basename(uri.fsPath)) ||
        !workspace.getConfiguration("trufflestar", uri).get("testExplorer", true)) return;
    const folder = workspace.getWorkspaceFolder(uri);
    if (!folder) return;
    const prefix = packagePrefix(folder.uri.fsPath, dirname(uri.fsPath));
    if (prefix) return { folder, prefix };
}

function message(item: Item, text: string) {
    const result = new vscode.TestMessage(text);
    if (item.uri && item.range) result.location = new vscode.Location(item.uri, item.range);
    return result;
}

// Use a separate invocation per label. A test_suite expands to its members,
// and a user's own BEP destination may leave us only the process exit code.
async function runLabel(run: vscode.TestRun, item: Item, binary: string, cwd: string, token: Token) {
    const cancelled = () => token.isCancellationRequested || run.token.isCancellationRequested;
    const summaries: Extract<BuildEvent, { type: "test" }>[] = [];
    const events = await watchBuildEvents(event => {
        if (event.type === "test") summaries.push(event);
    }, cwd, ["test", item.id]);
    let tail = "";
    let code: number | null;
    try {
        if (cancelled()) return run.skipped(item);
        run.started(item);
        code = await new Promise<number | null>((resolve, reject) => {
            const process = spawn(binary, ["test", ...events.args, item.id], {
                cwd, shell: false, windowsHide: true, stdio: ["ignore", "pipe", "pipe"]
            });
            let timer: NodeJS.Timeout | undefined;
            const stop = () => {
                if (timer) return;
                timer = setTimeout(() => process.kill("SIGKILL"), 3000);
                process.kill("SIGINT");
            };
            const handlers = [token.onCancellationRequested(stop), run.token.onCancellationRequested(stop)];
            for (const stream of [process.stdout, process.stderr]) {
                stream.setEncoding("utf8").on("data", (text: string) => {
                    tail = (tail + text).slice(-4096);
                    run.appendOutput(text.replace(/\r?\n/g, "\r\n"), undefined, item);
                });
            }
            process.once("error", reject);
            process.once("close", status => {
                clearTimeout(timer);
                handlers.forEach(handler => handler.dispose());
                resolve(status);
            });
        });
    } finally {
        await events.stop();
    }
    if (cancelled()) return run.skipped(item);
    const failed = summaries.find(s => s.status === "FAILED" || s.status === "TIMEOUT");
    const incomplete = summaries.find(s => s.status !== "PASSED" && s.status !== "FLAKY");
    const duration = summaries.length === 1 ? summaries[0].duration : undefined;
    if (failed || code === 3) {
        const reason = failed ? [failed.label, failed.status, failed.message].filter(Boolean).join(" ") :
            item.id + " failed";
        run.failed(item, message(item, reason + "\n" + tail.trim()), duration);
    } else if (incomplete || code !== 0) {
        const reason = incomplete ? incomplete.label + " " + incomplete.status :
            "Banda " + (code === null ? "was interrupted" : "exited " + code);
        run.errored(item, message(item, reason + "\n" + tail.trim()));
    } else {
        run.passed(item, duration);
    }
}

function selected(controller: vscode.TestController, request: vscode.TestRunRequest) {
    const excluded = new Set(request.exclude);
    const items = new Set<Item>();
    function add(item: Item) {
        if (excluded.has(item)) return;
        if (item.children.size) item.children.forEach(add);
        else if (item.parent && !excluded.has(item.parent)) items.add(item);
    }
    (request.include ?? controller.items).forEach(add);
    return items;
}

async function execute(controller: vscode.TestController, banda: Banda, request: vscode.TestRunRequest, token: Token) {
    const items = selected(controller, request);
    const run = controller.createTestRun(request);
    const paths = new Map<string, Promise<string | undefined>>();
    try {
        for (const item of items) run.enqueued(item);
        for (const item of items) {
            try {
                const uri = item.uri!;
                const pkg = buildFile(uri);
                if (!pkg || token.isCancellationRequested || run.token.isCancellationRequested) {
                    run.skipped(item);
                    continue;
                }
                const cwd = pkg.folder.uri.fsPath;
                if (!paths.has(cwd)) paths.set(cwd, banda.bazel(pkg.folder));
                const binary = await paths.get(cwd);
                if (!binary || token.isCancellationRequested || run.token.isCancellationRequested) {
                    run.skipped(item);
                    continue;
                }
                const doc = workspace.textDocuments.find(d => d.uri.toString() === uri.toString());
                if (doc?.isDirty && !await doc.save()) throw Error("Could not save " + uri.fsPath);
                // Recheck after a prompt, save participant or an edit during a previous test.
                const current = controller.items.get(uri.toString())?.children.get(item.id);
                if (current !== item || buildFile(uri)?.folder.uri.fsPath !== cwd) run.skipped(item);
                else await runLabel(run, item, binary, cwd, token);
            } catch (error) {
                run.errored(item, message(item, String(error)));
            }
        }
    } finally {
        run.end();
    }
}

export function registerTesting(context: vscode.ExtensionContext, banda: Banda) {
    const controller = vscode.tests.createTestController("trufflestar", "TruffleStar");
    const watcher = workspace.createFileSystemWatcher(pattern);
    const reading = new Map<string, symbol>();
    let generation = 0;
    let expanded = false;

    function remove(uri: vscode.Uri) {
        reading.delete(uri.toString());
        controller.items.delete(uri.toString());
    }

    function update(uri: vscode.Uri, text: string) {
        const pkg = buildFile(uri);
        if (!pkg) return remove(uri);
        const key = uri.toString();
        reading.delete(key);
        const children = new Map<string, Item>();
        const group = controller.items.get(key) ?? controller.createTestItem(key, pkg.prefix.slice(0, -1), uri);
        group.description = pkg.folder.name;
        for (const target of targets(text)) {
            if (!target.test) continue;
            const id = pkg.prefix + target.name;
            const child = group.children.get(id) ?? controller.createTestItem(id, target.name, uri);
            child.description = target.rule;
            child.range = new vscode.Range(target.line, target.character, target.line, target.character + target.rule.length);
            children.set(id, child);
        }
        if (!children.size) return remove(uri);
        group.children.replace([...children.values()]);
        if (!controller.items.get(key)) controller.items.add(group);
    }

    async function load(uri: vscode.Uri) {
        if (!buildFile(uri)) return remove(uri);
        const key = uri.toString();
        const open = workspace.textDocuments.find(doc => doc.uri.toString() === key);
        if (open) return update(uri, open.getText());
        const version = Symbol();
        reading.set(key, version);
        try {
            const bytes = await workspace.fs.readFile(uri);
            if (reading.get(key) === version) update(uri, Buffer.from(bytes).toString("utf8"));
        } catch {
            if (reading.get(key) === version) remove(uri);
        }
    }

    function opened(doc: vscode.TextDocument) {
        if (buildFile(doc.uri)) update(doc.uri, doc.getText());
    }

    async function refresh(token?: Token) {
        const version = ++generation;
        expanded = true;
        if (!workspace.isTrusted || !workspace.workspaceFolders?.some(folder =>
            workspace.getConfiguration("trufflestar", folder.uri).get("testExplorer", true))) return;
        const stale = new Set([...controller.items].map(([key]) => key));
        const files = await workspace.findFiles(pattern, undefined, undefined, token);
        if (version !== generation || token?.isCancellationRequested) return;
        for (const doc of workspace.textDocuments) stale.delete(doc.uri.toString());
        // Bound concurrent reads across large workspaces. Honor cancellation between batches.
        for (let i = 0; i < files.length; i += 8) {
            if (version !== generation || token?.isCancellationRequested) return;
            await Promise.all(files.slice(i, i + 8).map(uri => {
                stale.delete(uri.toString());
                return load(uri);
            }));
        }
        if (version === generation && !token?.isCancellationRequested) for (const key of stale) controller.items.delete(key);
    }

    function reset() {
        generation++;
        reading.clear();
        controller.items.forEach(item => { if (!buildFile(item.uri!)) remove(item.uri!); });
        workspace.textDocuments.forEach(opened);
        if (expanded) void refresh();
    }

    controller.resolveHandler = item => item ? undefined : refresh();
    controller.refreshHandler = refresh;
    context.subscriptions.push(
        controller, watcher, { dispose() { generation++; reading.clear(); } },
        controller.createRunProfile("Run with Banda", vscode.TestRunProfileKind.Run,
            (request, token) => execute(controller, banda, request, token), true),
        workspace.onDidOpenTextDocument(opened),
        workspace.onDidChangeTextDocument(e => { if (e.contentChanges.length) opened(e.document); }),
        workspace.onDidCloseTextDocument(doc => { if (buildFile(doc.uri)) void load(doc.uri); }),
        workspace.onDidChangeWorkspaceFolders(reset),
        workspace.onDidChangeConfiguration(e => { if (e.affectsConfiguration("trufflestar.testExplorer")) reset(); }),
        watcher.onDidCreate(load), watcher.onDidChange(load), watcher.onDidDelete(remove)
    );
    workspace.textDocuments.forEach(opened);
}
