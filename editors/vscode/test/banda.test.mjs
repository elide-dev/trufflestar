import assert from "node:assert/strict";
import { test } from "node:test";
import { mkdtemp, rm, writeFile } from "node:fs/promises";
import { join, resolve } from "node:path";
import { tmpdir } from "node:os";
import { build } from "esbuild";

test("Banda selection, Bazel settings and MCP approval remain separate", {
  skip: process.platform === "win32" && !process.env.BANDA_TEST_BINARY
}, async () => {
  const root = await mkdtemp(join(tmpdir(), "Banda editor "));
  try {
    await writeFile(join(root, "MODULE.bazel"), 'module(name = "editor")\n');
    const binary = process.env.BANDA_TEST_BINARY ? resolve(process.env.BANDA_TEST_BINARY) : join(root, "Banda executable");
    if (!process.env.BANDA_TEST_BINARY) {
      await writeFile(binary,
        '#!/bin/sh\ncase "$*" in\n--version) echo "bazel 9.4.0-trufflestar.7";;\n"mcp --help") echo "Serve MCP";;\n*) exit 1;;\nesac\n',
        { mode: 0o755 });
    }
    const folder = { uri: { fsPath: root, toString: () => "test-folder" }, name: "test" };
    const state = new Map();
    const settings = new Map([["bazel.executable", "bazel"]]);
    let provider;
    let approve = false;
    globalThis.testEditor = {
      window: {
        showOpenDialog: async () => [{ fsPath: binary }],
        showInformationMessage: async (_message, options, first) => options?.modal && approve ? first : undefined,
        showWarningMessage: async (_message, _options, first) => approve ? first : undefined
      },
      workspace: {
        workspaceFolders: [folder], isTrusted: true,
        onDidChangeWorkspaceFolders() {}, onDidChangeConfiguration() {},
        getWorkspaceFolder: () => folder,
        getConfiguration(section) {
          return {
            get: key => settings.get(section + "." + key),
            update: async (key, value, target) => {
              assert.equal(target, 2);
              settings.set(section + "." + key, value);
            }
          };
        }
      },
      ConfigurationTarget: { Workspace: 2 },
      extensions: { getExtension: id => id === "bazelbuild.vscode-bazel" },
      EventEmitter: class { fire() {} },
      lm: { registerMcpServerDefinitionProvider(_id, next) { provider = next; } },
      McpStdioServerDefinition: class {
        constructor(label, command, args) { Object.assign(this, { label, command, args }); }
      }
    };
    const bundle = await build({
      entryPoints: ["src/banda.ts"], bundle: true, write: false, platform: "node", format: "esm",
      plugins: [{
        name: "test-editor",
        setup(api) {
          api.onResolve({ filter: /^vscode$/ }, () => ({ path: "vscode", namespace: "test" }));
          api.onLoad({ filter: /.*/, namespace: "test" }, () => ({
            contents: "export const {window, workspace, commands, ConfigurationTarget, extensions, EventEmitter, lm, McpStdioServerDefinition, Task, ProcessExecution, TaskGroup, tasks, env, Uri, ProgressLocation} = globalThis.testEditor;"
          }));
        }
      }]
    });
    const { Banda } = await import("data:text/javascript;base64," + Buffer.from(bundle.outputFiles[0].contents).toString("base64"));
    const integration = new Banda({
      workspaceState: { get: key => state.get(key), update: async (key, value) => state.set(key, value) },
      subscriptions: []
    }, { appendLine: console.log });
    await integration.command("selectBanda");
    await integration.command("configureBazel");
    await integration.command("mcp");
    assert.equal(settings.get("bazel.executable"), "bazel");
    assert.deepEqual(await provider.provideMcpServerDefinitions(), []);
    approve = true;
    await integration.command("configureBazel");
    assert.equal(settings.get("bazel.executable"), binary);
    assert.deepEqual(await provider.provideMcpServerDefinitions(), []);
    await integration.command("mcp");
    const [server] = await provider.provideMcpServerDefinitions();
    assert.equal(server.command, binary);
    assert.equal(server.cwd, folder.uri);
    assert.deepEqual(server.args, ["mcp"]);
    assert.equal(await provider.resolveMcpServerDefinition(server), server);
    settings.set("trufflestar.bandaPath", "/different");
    assert.deepEqual(await provider.provideMcpServerDefinitions(), []);
    assert.equal(await provider.resolveMcpServerDefinition(server), undefined);
    settings.delete("trufflestar.bandaPath");
    await integration.command("mcp");
    assert.deepEqual(await provider.provideMcpServerDefinitions(), []);
  } finally {
    delete globalThis.testEditor;
    await rm(root, { recursive: true, force: true });
  }
});
