import assert from "node:assert/strict";
import { test } from "node:test";
import { copyFile, mkdir, mkdtemp, readFile, rm, symlink, writeFile } from "node:fs/promises";
import { delimiter, join, resolve } from "node:path";
import { tmpdir } from "node:os";
import { setTimeout as wait } from "node:timers/promises";
import { build } from "esbuild";

let instance = 0;
async function editor(root, binary) {
  const folder = { uri: { fsPath: root, toString: () => "test-folder" }, name: "test" };
  const state = new Map();
  const settings = new Map([["bazel.executable", "bazel"]]);
  const listeners = new Set();
  const end = execution => {
    for (const listener of listeners) listener({ execution });
  };
  const problems = new Map();
  let provider;
  const choices = { approve: false };
  globalThis.testEditor = {
    window: {
      showOpenDialog: async () => [{ fsPath: binary }],
      showInformationMessage: async (_message, options, first) => options?.modal && choices.approve ? first : undefined,
      showWarningMessage: async (_message, options, first) => options?.modal && choices.approve ? first : undefined,
      showInputBox: async () => "//app:target"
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
    Task: class {
      constructor(_definition, _folder, _name, _source, execution) { this.execution = execution; }
    },
    TaskGroup: { Build: "build", Test: "test" },
    ProcessExecution: class {
      constructor(path, args, options) { Object.assign(this, { path, args, options }); }
    },
    Diagnostic: class {
      constructor(range, message, severity) { Object.assign(this, { range, message, severity }); }
    },
    Range: class {
      constructor(line, column) { Object.assign(this, { line, column }); }
    },
    Uri: { file: name => name },
    DiagnosticSeverity: { Error: 0, Warning: 1 },
    languages: { createDiagnosticCollection: () => problems },
    tasks: {
      onDidEndTask(listener) {
        listeners.add(listener);
        return { dispose: () => listeners.delete(listener) };
      },
      executeTask(task) {
        if (!choices.defer) end(task.execution);
        return task.execution;
      }
    },
    ConfigurationTarget: { Workspace: 2 },
    debug: { startDebugging: async (scope, config) => ({ scope, config }) },
    extensions: { getExtension: id => id === "bazelbuild.vscode-bazel" },
    EventEmitter: class { fire() {} },
    lm: { registerMcpServerDefinitionProvider(_id, next) { provider = next; } },
    McpStdioServerDefinition: class {
      constructor(label, command, args, env) { Object.assign(this, { label, command, args, env }); }
    }
  };
  const bundle = await build({
    entryPoints: ["src/banda.ts"], bundle: true, write: false, platform: "node", format: "esm",
    plugins: [{
      name: "test-editor",
      setup(api) {
        api.onResolve({ filter: /^vscode$/ }, () => ({ path: "vscode", namespace: "test" }));
        api.onLoad({ filter: /.*/, namespace: "test" }, () => ({
          contents: `export const {
            window, workspace, commands, ConfigurationTarget, extensions, EventEmitter, lm,
            McpStdioServerDefinition, Task, ProcessExecution, TaskGroup, tasks, env, Uri,
            ProgressLocation, languages, Diagnostic, Range, DiagnosticSeverity, debug,
            DebugAdapterInlineImplementation
          } = globalThis.testEditor;`
        }));
      }
    }]
  });
  const { Banda } = await import("data:text/javascript;base64," + Buffer.from(bundle.outputFiles[0].contents).toString("base64") + "#" + ++instance);
  const integration = new Banda({
    workspaceState: { get: key => state.get(key), update: async (key, value) => state.set(key, value) },
    subscriptions: []
  }, { appendLine() {} });
  return { integration, settings, choices, provider, folder, problems, end };
}

test("late task completion cannot replace current problems or report paths outside the workspace", {
  skip: process.platform === "win32"
}, async () => {
  const root = await mkdtemp(join(tmpdir(), "Banda events "));
  try {
    const binary = join(root, "launcher");
    await writeFile(binary, '#!/bin/sh\necho "bazel 9.4.0-trufflestar.7"\n', { mode: 0o755 });
    const { integration, choices, settings, problems, end } = await editor(root, binary);
    settings.set("trufflestar.bandaPath", binary);
    choices.defer = true;
    const old = await integration.command("build");
    const active = await integration.command("test");
    const events = task => task.args[1].split("--build_event_json_file=")[1];
    const record = stderr => JSON.stringify({ progress: { stderr } });
    await writeFile(events(old), record("ERROR: BUILD:1: obsolete"));
    const line = "ERROR: app/BUILD:12:10: expected name\n";
    await writeFile(events(active), record(line + line + "WARNING: ../outside:3: skip"));
    end(active);
    end(old);
    for (let i = 0; i < 100 && !problems.size; i++) await wait(20);
    const file = join(root, "app", "BUILD");
    assert.deepEqual([...problems.keys()], [file]);
    assert.equal(problems.get(file).length, 1);
    const [problem] = problems.get(file);
    assert.deepEqual([problem.range.line, problem.range.column, problem.message], [11, 9, "expected name"]);
    const next = await integration.command("build");
    assert.equal(problems.size, 0);
    end(next);
  } finally {
    delete globalThis.testEditor;
    await rm(root, { recursive: true, force: true });
  }
});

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
    const { integration, settings, choices, provider, folder } = await editor(root, binary);
    await integration.command("selectBanda");
    await integration.command("configureBazel");
    await integration.command("mcp");
    assert.equal(settings.get("bazel.executable"), "bazel");
    assert.deepEqual(await provider.provideMcpServerDefinitions(), []);
    choices.approve = true;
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

test("Bazel aliases drive tasks, official settings and Tern without probing during MCP discovery", {
  skip: process.platform === "win32"
}, async () => {
  const dir = await mkdtemp(join(tmpdir(), "Banda PATH "));
  const root = join(dir, "workspace");
  const bin = join(dir, "bin");
  const log = join(dir, "probes");
  const bazel = join(bin, "bazel");
  const banda = join(bin, "banda");
  const stock = join(bin, "stock");
  const broken = join(bin, "broken");
  const script = async (path, body) => writeFile(path, "#!/bin/sh\n" + body + "\n", { mode: 0o755 });
  const shim = (path, version) => script(path, `
    echo "$0 $*" >> "$BANDA_TEST_DIR/probes"
    [ -f MODULE.bazel ] || exit 3
    case "$*" in
      --version) echo "bazel ${version}" ;;
      "mcp --help") echo "Serve MCP" ;;
      *) exit 4 ;;
    esac`);
  const before = process.env.PATH;
  try {
    await mkdir(root);
    await mkdir(bin);
    await writeFile(join(root, "MODULE.bazel"), "");
    await writeFile(log, "");
    // The alias must keep its own argv[0]. Never canonicalize a shim before launching it.
    await shim(join(bin, "launcher"), "9.4.0-trufflestar.7");
    await symlink("launcher", bazel);
    await shim(banda, "9.4.0-trufflestar.7");
    await shim(stock, "9.4.0");
    await script(broken, 'echo "$0 $*" >> "$BANDA_TEST_DIR/probes"; exit 1');
    await script(join(root, "bazel"), 'echo workspace >> "$BANDA_TEST_DIR/probes"');
    const linked = join(bin, "linked");
    await symlink(join(root, "bazel"), linked);
    const { integration, settings, provider, choices, folder } = await editor(root, banda);
    process.env.PATH = [".", root, bin].join(delimiter);
    process.env.BANDA_TEST_DIR = dir;
    choices.approve = true;
    const probes = () => readFile(log, "utf8");
    assert.deepEqual(await provider.provideMcpServerDefinitions(), []);
    assert.equal(await probes(), "");
    const buildTask = await integration.command("build");
    assert.equal(buildTask.path, bazel);
    assert.deepEqual([buildTask.args[0], buildTask.args[2]], ["build", "//app:target"]);
    assert.match(buildTask.args[1], /^--default_override=0:always=--build_event_json_file=/);
    assert.equal(buildTask.options.cwd, root);
    assert.equal(buildTask.options.env, undefined);
    assert.equal(await probes(), bazel + " --version\n");
    assert.deepEqual(await integration.verified(folder), { path: bazel, version: "9.4.0-trufflestar.7" });
    const launch = await integration.command("debugBazel", folder);
    assert.equal(launch.scope, folder);
    assert.equal(launch.config.type, "trufflestar-build");
    assert.equal(launch.config.target, "//app:target");

    for (const executable of [stock, broken, linked, "./bazel"]) {
      settings.set("bazel.executable", executable);
      assert.equal((await integration.command("test")).path, bazel);
    }
    assert.ok((await probes()).includes(stock + " --version"));
    assert.ok((await probes()).includes(broken + " --version"));
    assert.ok(!(await probes()).includes("workspace"));
    await integration.command("configureBazel");
    assert.equal(settings.get("bazel.executable"), bazel);

    await integration.command("mcp");
    const prior = await probes();
    const [server] = await provider.provideMcpServerDefinitions();
    assert.equal(server.command, bazel);
    assert.equal(server.env, undefined);
    assert.equal(await probes(), prior);
    assert.equal(await provider.resolveMcpServerDefinition(server), server);
    assert.equal(await probes(), prior + bazel + " --version\n" + bazel + " mcp --help\n");

    // A fake Tern CLI records the exact new-tab command without opening a terminal.
    const dispatcher = join(dir, "plugins", "bazel", "dispatch.mjs");
    await mkdir(join(dir, "plugins", "bazel"), { recursive: true });
    await writeFile(dispatcher, "");
    await script(join(bin, "node"), "echo 22");
    await script(join(bin, "tern"), `
      case "$1 $2" in
        "plugin list") echo '{"plugins":[{"id":"bazel","status":"ready","version":"0.5.0"}]}' ;;
        "plugin dir") printf '{"dir":"%s/plugins"}' "$BANDA_TEST_DIR" ;;
        "new tab") printf '%s\\n' "$@" > "$BANDA_TEST_DIR/tab" ;;
        *) exit 5 ;;
      esac`);
    await integration.command("ternBuild");
    const args = (await readFile(join(dir, "tab"), "utf8")).trim().split("\n");
    assert.deepEqual(args, ["new", "tab", "--cwd", root, "--keep-open", "--",
      join(bin, "node"), dispatcher, bazel, "build", "//app:target"]);

    await shim(join(bin, "launcher"), "9.4.0");
    await assert.rejects(provider.resolveMcpServerDefinition(server), /Banda version/);
    assert.equal((await integration.command("build")).path, banda);
    settings.set("trufflestar.bandaPath", stock);
    assert.equal(await integration.command("build"), undefined, "explicit settings fail closed");
    settings.delete("trufflestar.bandaPath");
    await shim(banda, "9.4.0");
    assert.equal(await integration.command("build"), undefined, "never run a task with stock Bazel");
    globalThis.testEditor.workspace.isTrusted = false;
    const last = await probes();
    await assert.rejects(integration.command("build"), /Trust/);
    assert.equal(await integration.verified(folder), undefined);
    assert.equal(await integration.bazel(folder), undefined);
    assert.deepEqual(await provider.provideMcpServerDefinitions(), []);
    assert.equal(await probes(), last);
  } finally {
    process.env.PATH = before;
    delete process.env.BANDA_TEST_DIR;
    delete globalThis.testEditor;
    await rm(dir, { recursive: true, force: true });
  }
});

test("a native Banda alias on PATH works without selecting a binary", {
  skip: !process.env.BANDA_TEST_BINARY
}, async () => {
  const dir = await mkdtemp(join(tmpdir(), "Banda alias "));
  const root = join(dir, "workspace");
  const before = process.env.PATH;
  try {
    await mkdir(root);
    await writeFile(join(root, "MODULE.bazel"), "");
    const alias = join(dir, process.platform === "win32" ? "bazel.exe" : "bazel");
    const binary = resolve(process.env.BANDA_TEST_BINARY);
    if (process.platform === "win32") await copyFile(binary, alias);
    else await symlink(binary, alias);
    const { integration } = await editor(root, binary);
    process.env.PATH = dir;
    assert.equal((await integration.command("build")).path, alias);
  } finally {
    process.env.PATH = before;
    delete globalThis.testEditor;
    await rm(dir, { recursive: true, force: true });
  }
});
