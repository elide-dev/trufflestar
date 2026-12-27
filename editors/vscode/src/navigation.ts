import * as vscode from "vscode";
import type { Middleware } from "vscode-languageclient/node";
import { open, realpath, stat } from "node:fs/promises";
import { basename, dirname, isAbsolute, join, relative, sep } from "node:path";
import { declaration, literalAt, referenceAt } from "./references";
import { targets } from "./targets";

const { workspace } = vscode;
const limit = 1024 * 1024;
const builds = ["BUILD.bazel", "BUILD"];
const markers = ["MODULE.bazel", "REPO.bazel", "WORKSPACE.bazel", "WORKSPACE"];
// Files reached through bazel-out can be outside every workspace folder.
// Remember only actual destinations, never grant their parent general access.
const destinations = new Map<string, { root: string; main: string }>();

function inside(root: string, file: string) {
    const path = relative(root, file);
    return !isAbsolute(path) && path !== ".." && !path.startsWith(".." + sep);
}

function validPart(part: string) {
    return /^[A-Za-z0-9_.+-]{1,255}$/.test(part) && !/^\.+$/.test(part);
}

// Only explicit Bazel labels. In particular, never treat a string as an OS path.
function label(value: string) {
    if (value.length > 4096) return;
    const match = /^(?:(?:(@@?)([^/]+))?\/\/([^:]*))?:(.*)$/.exec(value);
    if (!match) return;
    const [, sigil, repo, pkg, name] = match;
    if ((repo && !validPart(repo)) || (pkg && !pkg.split("/").every(validPart)) ||
        (name && !name.split("/").every(validPart))) return;
    return { repo, canonical: sigil === "@@", pkg, name };
}

function buffer(path: string) {
    return workspace.textDocuments.find(doc => doc.uri.scheme === "file" && doc.uri.fsPath === path);
}

async function firstFile(directory: string, names: string[]) {
    for (const name of names) {
        const path = join(directory, name);
        if (buffer(path) || (await stat(path).catch(() => undefined))?.isFile()) return path;
    }
}

// Standard Bazel convenience links cover both the execroot's symlink forest
// and repositories materialized but unused by the latest build. Do not guess
// repo mappings or fetch absent repositories.
async function external(workspaceRoot: string, repo: string, canonical: boolean) {
    const roots = [join(workspaceRoot, "bazel-" + basename(workspaceRoot), "external")];
    const out = await realpath(join(workspaceRoot, "bazel-out")).catch(() => undefined);
    if (out && basename(out) === "bazel-out" && basename(dirname(dirname(out))) === "execroot") {
        roots.push(join(out, "../../..", "external"));
    }
    for (const name of canonical ? [repo] : [repo, repo + "+"]) {
        for (const root of roots) {
            const path = join(root, name);
            if ((await stat(path).catch(() => undefined))?.isDirectory()) return path;
        }
    }
}

async function resolve(doc: vscode.TextDocument, value: string, token: vscode.CancellationToken) {
    const parsed = label(value);
    const origin = destinations.get(doc.uri.fsPath);
    const folder = workspace.getWorkspaceFolder(origin ? vscode.Uri.file(origin.main) : doc.uri);
    if (!parsed || !folder || token.isCancellationRequested) return;
    const { repo, canonical, pkg, name } = parsed;
    let root = origin?.root ?? folder.uri.fsPath;
    let directory = dirname(doc.uri.fsPath);
    if (!inside(root, directory)) return;
    // Respect nested workspaces and the enclosing package for :relative labels.
    for (let level = 0; directory !== root; level++, directory = dirname(directory)) {
        if (level >= 32 || token.isCancellationRequested) return;
        if (pkg === undefined && await firstFile(directory, builds)) break;
        if (await firstFile(directory, markers)) {
            root = directory;
            break;
        }
    }
    const main = origin?.main ?? root;
    if (repo) {
        const path = await external(main, repo, canonical);
        if (!path) return;
        root = path;
    }
    return { root, main, directory: pkg === undefined ? directory : join(root, pkg), name };
}

async function source(root: string, path: string, token: vscode.CancellationToken) {
    if (token.isCancellationRequested) return;
    const actual = await realpath(path);
    if (!inside(await realpath(root), actual)) return;
    const doc = buffer(path) ?? buffer(actual);
    if (doc) {
        const text = doc.getText();
        if (text.length <= limit) return text;
        return;
    }
    const info = await stat(actual);
    if (!info.isFile() || info.size > limit || token.isCancellationRequested) return;
    const file = await open(actual, "r");
    try {
        const bytes = Buffer.alloc(info.size);
        const { bytesRead } = await file.read(bytes);
        if (bytesRead === info.size) return bytes.toString("utf8");
    } finally {
        await file.close();
    }
}

async function buildTargets(root: string, directory: string, token: vscode.CancellationToken) {
    const path = await firstFile(directory, builds);
    if (!path) return;
    const text = await source(root, path, token);
    if (text && !token.isCancellationRequested) return { path, rules: targets(text) };
}

async function definition(doc: vscode.TextDocument, offset: number, token: vscode.CancellationToken) {
    const text = doc.getText();
    if (text.length > limit) return;
    const ref = referenceAt(text, offset);
    if (!ref) return;
    const result = await resolve(doc, ref.label, token);
    if (!result?.name) return;
    const { root, main, directory, name } = result;
    function location(path: string, hit: { line: number; character: number }) {
        if (root !== main) {
            if (destinations.size >= 64) destinations.delete(destinations.keys().next().value!);
            destinations.set(path, { root, main });
        }
        return new vscode.Location(vscode.Uri.file(path), new vscode.Position(hit.line, hit.character));
    }
    if (/\.(bzl|star|scl)$/.test(name)) {
        const path = join(directory, name);
        const contents = await source(root, path, token);
        if (contents === undefined || token.isCancellationRequested) return;
        const hit = ref.symbol ? declaration(contents, ref.symbol) : { line: 0, character: 0 };
        if (hit) return location(path, hit);
    } else if (!ref.symbol) {
        const build = await buildTargets(root, directory, token);
        const hit = build?.rules.find(rule => rule.name === name);
        if (build && hit) return location(build.path, hit);
    }
}

export const navigationMiddleware: Middleware = {
    async provideDefinition(doc, position, token, next) {
        const version = doc.version;
        const local = await next(doc, position, token);
        if (doc.uri.scheme !== "file" || !workspace.isTrusted || token.isCancellationRequested ||
            doc.version !== version || Array.isArray(local)) return local;
        // Redirect the language server's own binding (including aliases), so a
        // shadowing local stays local and missing imports keep a useful fallback.
        if (local && local.uri.toString() !== doc.uri.toString()) return local;
        const offset = doc.offsetAt(local?.range.start ?? position);
        const hit = await definition(doc, offset, token).catch(() => undefined);
        return doc.version === version && !token.isCancellationRequested ? hit ?? local : undefined;
    }
};

async function complete(doc: vscode.TextDocument, position: vscode.Position, token: vscode.CancellationToken) {
    if (!workspace.isTrusted || token.isCancellationRequested || doc.uri.scheme !== "file") return;
    const version = doc.version;
    const text = doc.getText();
    if (text.length > limit) return;
    const at = doc.offsetAt(position);
    const literal = literalAt(text, at);
    if (!literal || !label(literal.value)) return;
    const result = await resolve(doc, text.slice(literal.start, at), token);
    if (!result) return;
    const build = await buildTargets(result.root, result.directory, token);
    if (!build || token.isCancellationRequested || doc.version !== version) return;
    const range = new vscode.Range(doc.positionAt(at - result.name.length), doc.positionAt(literal.start + literal.value.length));
    return build.rules.filter(rule => rule.name.startsWith(result.name)).slice(0, 256).map(rule => {
        const item = new vscode.CompletionItem(rule.name, vscode.CompletionItemKind.Reference);
        item.detail = rule.rule + " target";
        item.range = range;
        return item;
    });
}

export function registerNavigation(context: vscode.ExtensionContext) {
    const selector = ["starlark", "bazel"].map(language => ({ language, scheme: "file" }));
    context.subscriptions.push(vscode.languages.registerCompletionItemProvider(selector, {
        provideCompletionItems(doc, position, token) {
            if (!workspace.getConfiguration("trufflestar", doc.uri).get("languageServer.enabled", true)) return;
            return complete(doc, position, token).catch(() => undefined);
        }
    }, ":"));
}
