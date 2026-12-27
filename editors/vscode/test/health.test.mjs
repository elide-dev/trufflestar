import assert from "node:assert/strict";
import { test } from "node:test";
import { build } from "esbuild";

// No environment probes, real extensions or host settings in these tests.
const bundle = await build({
  entryPoints: ["src/health.ts"], bundle: true, write: false, platform: "node", format: "esm",
  plugins: [{
    name: "health-fixture",
    setup(api) {
      api.onResolve({ filter: /^(vscode|\.\/tern|\.\/runtime)$/ }, ({ path }) => ({ path, namespace: "fixture" }));
      api.onLoad({ filter: /.*/, namespace: "fixture" }, () => ({
        contents: "export const {workspace, window, extensions, commands, Uri, FileType, ProgressLocation, findJava, findTern, installed, nodeForTern} = globalThis.health;"
      }));
    }
  }]
});

let instance = 0;
async function fixture() {
  const folder = { uri: { scheme: "file", fsPath: "/demo" }, name: "example" };
  const calls = [], probes = [];
  const state = {
    calls, probes, folder, files: new Map([["MODULE.bazel", ""], [".bazelversion", "9.4.0\n"]]),
    binary: { path: "/tools/bazel", version: "9.4.0-trufflestar.7" },
    plugin: { version: "0.5.0", status: "ready" }, official: true, config: {}, scopes: {}
  };
  const probe = (name, value) => async () => {
    probes.push(name);
    if (state.fail?.includes(name)) throw Error(name);
    return value();
  };
  const banda = {
    verified: probe("banda", () => state.binary), mcpRegistered: probe("registered", () => state.registered),
    async command(...args) { calls.push(args); }
  };
  const workspace = state.workspace = {
    isTrusted: true,
    fs: {
      async stat(path) {
        probes.push(path);
        if (!state.files.has(path)) throw Object.assign(Error(), { code: "FileNotFound" });
        return { type: 1, size: state.files.get(path).length };
      },
      async readFile(path) { return Buffer.from(state.files.get(path)); }
    },
    getConfiguration: () => ({
      get: (key, fallback) => state.config[key] ?? fallback, inspect: key => state.scopes[key]
    })
  };
  globalThis.health = {
    workspace, ProgressLocation: { Window: 1 }, FileType: { File: 1 }, Uri: { joinPath: (_uri, name) => name },
    extensions: { getExtension: id => state.official && id === "bazelbuild.vscode-bazel" },
    window: {
      withProgress: (_options, run) => run(),
      showQuickPick: items => { state.items = items; return items.find(item => item.label.endsWith(state.pick)); }
    },
    commands: { executeCommand: (...args) => calls.push(args) },
    findJava: probe("java", () => "/jdk/bin/java"), findTern: probe("tern", () => "/tools/tern"),
    installed: probe("plugin", () => state.plugin), nodeForTern: probe("node", () => "/tools/node")
  };
  const { checkWorkspace } = await import("data:text/javascript;base64," +
    Buffer.from(bundle.outputFiles[0].contents).toString("base64") + "#" + ++instance);
  state.run = () => checkWorkspace(folder, banda);
  state.row = name => state.items.find(item => item.label.includes(name));
  return state;
}

test("only an explicit trusted local check probes tools and files", async () => {
  const s = await fixture();
  s.workspace.isTrusted = false;
  await assert.rejects(s.run, /trusted/);
  s.workspace.isTrusted = true;
  s.folder.uri.scheme = "untitled";
  await assert.rejects(s.run, /trusted/);
  assert.deepEqual(s.probes, []);
  assert.deepEqual(s.calls, []);
});

test("workspace report distinguishes version pins, conflicting providers and tool readiness", async () => {
  const s = await fixture();
  await s.run();
  assert.equal(s.row("Workspace root").description, "MODULE.bazel");
  assert.match(s.row(".bazelversion").description, /Bazel base/);
  assert.match(s.row("Bazel extension").description, /Two language/);
  assert.equal(s.row("Banda MCP").action, "mcp");
  assert.equal(s.row("Bazel in Tern").description, "0.5.0 · ready");
  assert.equal(s.row("Node.js").description, "/tools/node");
  s.scopes.enableLanguageSupport = { workspaceValue: false };
  s.scopes["languageSupport.enable"] = { globalValue: true };
  s.files.set(".bazelversion", s.binary.version);
  s.registered = true;
  await s.run();
  assert.equal(s.row("Bazel extension").description, "Installed");
  assert.equal(s.row(".bazelversion").description, "Exact match");
  assert.equal(s.row("Banda MCP").description, "Registered");
  assert.deepEqual(s.calls, []);
  s.binary.version = "9.4.0-trufflestar.6";
  s.registered = false;
  s.pick = ".bazelversion   9.4.0-trufflestar.7";
  await s.run();
  assert.match(s.row(".bazelversion").description, /Differs/);
  assert.equal(s.row("Banda MCP").action, undefined);
  assert.deepEqual(s.calls, [["selectBanda", s.folder]]);
});

test("independent checks survive missing tools and use the selected folder for actions", async () => {
  const s = await fixture();
  s.files.clear();
  s.plugin = s.binary = undefined;
  s.official = false;
  s.fail = ["java", "node"];
  s.pick = "Bazel extension";
  await s.run();
  assert.match(s.row("Workspace root").label, /warning/);
  assert.match(s.row("Java").label, /warning/);
  assert.match(s.row("Node.js").description, /PATH/);
  assert.match(s.row("Banda MCP").description, /Preview 7/);
  assert.equal(s.row("Banda").action, "selectBanda");
  s.pick = "Bazel in Tern";
  await s.run();
  s.pick = "Java 25+";
  await s.run();
  assert.deepEqual(s.calls, [
    ["configureBazel", s.folder], ["tern", s.folder], ["workbench.action.openSettings", "trufflestar.javaHome"]
  ]);
});
