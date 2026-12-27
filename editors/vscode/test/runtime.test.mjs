import assert from "node:assert/strict";
import { readFile, mkdtemp, readdir, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import test from "node:test";
import { build } from "esbuild";

// Test the actual TypeScript without loading an editor or touching any user profile.
async function load(source, define = {}) {
  const bundle = await build({ entryPoints: [source], platform: "node", format: "esm", bundle: true, write: false, define });
  return import("data:text/javascript;base64," + Buffer.from(bundle.outputFiles[0].contents).toString("base64"));
}
const runtime = await load("src/runtime.ts");
const tern = await load("src/tern.ts");

test("Windows discovery accepts bazel and bazel.exe and keeps the configured path first", async () => {
  const windows = await load("src/runtime.ts", { "process.platform": '"win32"' });
  const dir = await mkdtemp(join(tmpdir(), "Banda discovery "));
  const previous = process.env.PATH;
  try {
    const bazel = join(dir, "bazel.exe");
    const banda = join(dir, "banda.exe");
    const selected = join(dir, "my bazel.exe");
    for (const path of [bazel, banda, selected]) await writeFile(path, "", { mode: 0o755 });
    process.env.PATH = dir;
    assert.equal(await windows.executable("bazel.exe"), bazel);
    assert.deepEqual(await windows.bandaCandidates("bazel", []), [bazel, banda]);
    assert.deepEqual(await windows.bandaCandidates("bazel.exe", []), [bazel, banda]);
    assert.deepEqual(await windows.bandaCandidates(selected, []), [selected, bazel, banda]);
    assert.deepEqual(await windows.bandaCandidates(selected, [dir]), []);
  } finally {
    process.env.PATH = previous;
    await rm(dir, { recursive: true, force: true });
  }
});

test("launch Java with one classpath argument and separate service entry points", () => {
  const jar = resolve("directory with spaces", "servers.jar");
  for (const service of ["lsp", "dap"]) {
    const args = runtime.serverArgs(jar, service);
    assert.equal(args[args.indexOf("-cp") + 1], jar);
    assert.equal(args.at(-1), "dev.trufflestar." + (service === "dap" ? "DebugAdapter" : "LanguageServer"));
    assert.ok(!args.includes("--stdio"), "the language client adds --stdio");
  }
  assert.equal(runtime.javaVersion('java version "25.0.4.1.1"'), 25);
  assert.equal(runtime.javaVersion('openjdk version "21-ea"'), 21);
  assert.equal(runtime.javaVersion("unknown"), 0);
});

test("derive package labels relative to one workspace", () => {
  const root = resolve("example");
  assert.equal(runtime.defaultTarget(root, root), "//:all");
  assert.equal(runtime.defaultTarget(root, join(root, "lib", "core")), "//lib/core:all");
  assert.equal(runtime.defaultTarget(root, resolve("elsewhere")), "//...");
});

test("Tern offers require a Tern pane, including opt-out handling", () => {
  assert.equal(tern.inTern({ TERM_PROGRAM: "vscode" }), false);
  assert.equal(tern.inTern({ TERN_PANE: "42" }), true);
  assert.equal(tern.inTern({ TERN_BAZEL_ROOT: "/test", TERN_TSP: "0" }), false);
});

test("refuse unverified Tern downloads before writing or extracting", async () => {
  const dir = await mkdtemp(join(tmpdir(), "trufflestar-check-"));
  try {
    await assert.rejects(tern.unpack(new Uint8Array([1,2,3]), dir), /checksum/);
    assert.deepEqual(await readdir(dir), []);
  } finally { await rm(dir, { recursive: true, force: true }); }
});

test("VSIX entry points and notices are built and the debugger accepts Starlark", async () => {
  const pkg = JSON.parse(await readFile("package.json", "utf8"));
  assert.equal(pkg.capabilities.untrustedWorkspaces.supported, false);
  assert.equal(pkg.contributes.debuggers[0].type, "trufflestar");
  assert.ok(pkg.contributes.breakpoints.some(x => x.language === "starlark"));
  assert.ok((await readFile(pkg.main)).length > 0);
  assert.match(await readFile("out/ThirdPartyNotices.txt", "utf8"), /vscode-languageclient/);
});
