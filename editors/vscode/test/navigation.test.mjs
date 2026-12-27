import assert from "node:assert/strict";
import { mkdir, mkdtemp, realpath, rm, symlink, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { test } from "node:test";
import { build } from "esbuild";

const bundle = await build({
  entryPoints: ["src/navigation.ts"], bundle: true, write: false, platform: "node", format: "esm",
  plugins: [{
    name: "test-editor",
    setup(api) {
      api.onResolve({ filter: /^vscode$/ }, () => ({ path: "vscode", namespace: "test" }));
      api.onLoad({ filter: /.*/, namespace: "test" }, () => ({
        contents: `
          export const workspace = { textDocuments: [], isTrusted: true, getConfiguration: () => ({ get: () => true }) };
          export const Uri = { file: fsPath => ({ fsPath, scheme: "file", toString: () => fsPath }) };
          export const languages = { registerCompletionItemProvider: (_, p, trigger) => ({ ...p, trigger }) };
          export const Position = class { constructor(line, character) { Object.assign(this, {line, character}); } };
          export const Range = class { constructor(start, end) { Object.assign(this, {start, end}); } };
          export const Location = class { constructor(uri, position) { this.uri = uri; this.range = new Range(position, position); } };
          export const CompletionItem = class { constructor(label) { this.label = label; } };
          export const CompletionItemKind = { Reference: 17 };
          globalThis.navEditor = { workspace, Uri };
        `
      }));
    }
  }]
});
const { navigationMiddleware, registerNavigation } =
  await import("data:text/javascript;base64," + Buffer.from(bundle.outputFiles[0].contents).toString("base64"));
const { workspace, Uri } = globalThis.navEditor;
const subscriptions = [];
registerNavigation({ subscriptions });
const [provider] = subscriptions;

async function fixture(t) {
  const temp = await realpath(await mkdtemp(join(tmpdir(), "starlark editor ")));
  t.after(() => rm(temp, { recursive: true, force: true }));
  const root = join(temp, "workspace");
  workspace.isTrusted = true;
  workspace.textDocuments = [];
  workspace.getWorkspaceFolder = () => ({ uri: Uri.file(root) });
  const save = async (relative, text) => {
    const path = join(root, relative);
    await mkdir(dirname(path), { recursive: true });
    await writeFile(path, text);
    return path;
  };
  const doc = (text, name = "app/BUILD.bazel") => ({
    getText: () => text, offsetAt: offset => offset, positionAt: offset => offset,
    uri: Uri.file(join(root, name)), version: 1
  });
  const definitions = (document, at, local, token = {}) =>
    navigationMiddleware.provideDefinition(document, at, token, () => local);
  const complete = (document, at = document.getText().length, token = {}) =>
    provider.provideCompletionItems(document, at, token);
  await save("MODULE.bazel", "");
  await save("app/BUILD.bazel", 'cc_library(name = "lib")\n');
  return { root, save, doc, definitions, complete };
}

test("multiline loads, paths, renamed imports and local shadowing use the LSP's binding", async t => {
  const { doc, save, definitions } = await fixture(t);
  const path = await save("pkg/defs.bzl", [
    '"""def emit():\nignored"""',
    "def other():",
    "    def emit(): pass",
    "    return emit",
    "def emit(name):",
    "    pass",
    "VERSION = '🌞'"
  ].join("\r\n"));
  const text = [
    "load(",
    '    "//pkg:defs.bzl",',
    '    "VERSION", # comment',
    '    run = "emit",',
    ")",
    'run("hello")',
    "def f(run): return run"
  ].join("\n");
  const input = doc(text);
  const binding = start => ({ uri: input.uri, range: { start } });
  const hit = async (at, line, character, local) => {
    const location = await definitions(input, at, local);
    assert.equal(location?.uri.fsPath, path);
    assert.deepEqual([location.range.start.line, location.range.start.character], [line, character]);
  };
  await hit(text.indexOf("defs"), 0, 0);
  await hit(text.indexOf("VERSION"), 7, 0);
  await hit(text.indexOf("run"), 5, 4);
  await hit(text.indexOf("emit"), 5, 4);
  await hit(text.indexOf("run("), 5, 4, binding(text.indexOf("run")));
  const parameter = binding(text.indexOf("run):"));
  assert.equal(await definitions(input, text.lastIndexOf("run"), parameter), parameter);
  const missing = doc('load(":missing.bzl", "run")\nrun()');
  const fallback = binding(missing.getText().indexOf("run"));
  assert.equal(await definitions(missing, 29, fallback), fallback);
});

test("package-relative labels use nearest BUILD, prefer BUILD.bazel and honor open buffers", async t => {
  const { doc, save, definitions, complete } = await fixture(t);
  await save("app/BUILD", 'filegroup(name = "wrong")');
  const path = await save("app/helpers.bzl", "def emit(): pass");
  workspace.textDocuments.push(
    doc('# unsaved\ncc_test(name = "lib_test")\ncc_test(name = "lib" + suffix)'),
    doc("# unsaved\ndef emit(): pass", "app/helpers.bzl")
  );
  const input = doc('load(":helpers.bzl", "emit")\ndeps = [":lib_test"]', "app/sub/x.bzl");
  const symbol = await definitions(input, input.getText().indexOf("emit"));
  assert.equal(symbol?.uri.fsPath, path);
  assert.equal(symbol.range.start.line, 1);
  const start = input.getText().indexOf("lib_test");
  const target = await definitions(input, start + 1);
  assert.equal(target?.range.start.line, 1);
  assert.equal(provider.trigger, ":");
  const items = await complete(input, start + 2);
  assert.deepEqual(items.map(i => [i.label, i.range.start, i.range.end]), [["lib_test", start, start + 8]]);
  assert.deepEqual((await complete(doc('deps = ["//app:l'))).map(i => i.label), ["lib_test"]);
  assert.equal(await complete(doc('deps = [":lib"] # ":l')), undefined);
  assert.equal(await complete(doc('description = """deps = [":l"]"""'), 28), undefined);
});

test("materialized repositories through execroot and bazel-out, apparent and canonical names", async t => {
  const { root, doc, save, definitions, complete } = await fixture(t);
  const base = join(root, "..", "output");
  const execroot = join(base, "execroot", "_main");
  await mkdir(join(execroot, "bazel-out"), { recursive: true });
  await symlink(join(execroot, "bazel-out"), join(root, "bazel-out"), "junction");
  const paths = [
    ["@foo", "bazel-workspace/external/foo+"],
    ["@bar", "../output/external/bar"],
    ["@@x++tools+sdk", "../output/external/x++tools+sdk"]
  ];
  for (const [repo, folder] of paths) {
    const contents = 'load("//api:helper.bzl", "helper")\ndef hello(): pass';
    const path = await save(folder + "/api/defs.bzl", contents);
    const helper = await save(folder + "/api/helper.bzl", "def helper(): pass");
    await save(folder + "/api/BUILD", 'filegroup(name = "a")');
    const text = 'load("' + repo + '//api:defs.bzl", "hello")';
    const hit = await definitions(doc(text), text.indexOf("hello"));
    assert.equal(hit?.uri.fsPath, path);
    const imported = { ...doc(contents), uri: hit.uri };
    assert.equal((await definitions(imported, contents.indexOf('"helper"') + 2))?.uri.fsPath, helper);
    assert.deepEqual((await complete(doc('deps = ["' + repo + '//api:'))).map(i => i.label), ["a"]);
  }
  assert.equal(await complete(doc('deps = ["@@foo//api:')), undefined);
  assert.equal(await complete(doc('deps = ["@unfetched//api:')), undefined);
});

test("reject traversal, links outside a repo, oversized files and untrusted or cancelled requests", async t => {
  const { root, doc, save, definitions, complete } = await fixture(t);
  await save("../outside/defs.bzl", "def exported(): pass");
  await save("../outside/BUILD", 'filegroup(name="private")');
  await symlink(join(root, "../outside"), join(root, "linked"), "junction");
  await save("app/huge.bzl", " ".repeat(1024 * 1024 + 1));
  for (const label of ["//../outside:defs.bzl", "//linked:defs.bzl", ":huge.bzl", ":../../outside/defs.bzl",
    "@..//outside:defs.bzl", "//:../outside/defs.bzl", "//linked:\\defs.bzl"]) {
    assert.equal(await definitions(doc('load("' + label + '", "exported")'), 8), undefined, label);
  }
  assert.equal(await complete(doc('deps = ["//linked:')), undefined);
  const input = doc('deps = ["//app:');
  assert.equal(await complete(input, undefined, { isCancellationRequested: true }), undefined);
  workspace.isTrusted = false;
  assert.equal(await complete(input), undefined);
});
