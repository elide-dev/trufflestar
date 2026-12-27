import assert from "node:assert/strict";
import { EventEmitter } from "node:events";
import { join, resolve } from "node:path";
import { PassThrough } from "node:stream";
import { test } from "node:test";
import { build } from "esbuild";

class Items extends Map {
  constructor(parent) { super(); this.parent = parent; }
  add(item) { item.parent = this.parent; this.set(item.id, item); }
  replace(items) { this.clear(); for (const item of items) this.add(item); }
}

function token() {
  const listeners = new Set();
  return {
    onCancellationRequested(fn) { listeners.add(fn); return { dispose() { listeners.delete(fn); } }; },
    cancel() { this.isCancellationRequested = true; listeners.forEach(fn => fn()); }
  };
}

const bundle = await build({
  entryPoints: ["src/testing.ts"], bundle: true, write: false, platform: "node", format: "esm",
  plugins: [{
    name: "test-controller",
    setup(api) {
      api.onResolve({ filter: /^(vscode|\.\/bep|node:child_process)$/ }, ({ path }) => ({ path, namespace: "mock" }));
      api.onLoad({ filter: /.*/, namespace: "mock" }, () => ({
        contents: "export const { workspace, tests, TestRunProfileKind, Range, Location, TestMessage, watchBuildEvents, spawn, execFile } = globalThis.controllerFixture;"
      }));
    }
  }]
});

let instance = 0;
async function editor() {
  const uri = fsPath => ({ scheme: "file", fsPath, toString: () => fsPath });
  const folder = { name: "demo", uri: uri(resolve("project with spaces")) };
  const file = uri(join(folder.uri.fsPath, "pkg", "BUILD.bazel"));
  const log = [];
  const calls = [];
  const controller = {
    items: new Items(),
    createTestItem(id, label, uri) {
      const item = { id, label, uri };
      item.children = new Items(item);
      return item;
    },
    createRunProfile(_name, _kind, run) { this.run = run; },
    createTestRun() {
      const run = { token: token(), appendOutput() {}, end: () => log.push("end") };
      for (const method of ["enqueued", "started", "skipped", "failed", "errored", "passed"]) {
        run[method] = (item, ...args) => log.push([method, item.id, ...args]);
      }
      return run;
    }
  };
  const workspace = {
    isTrusted: true, textDocuments: [], workspaceFolders: [folder], enabled: true,
    onDidOpenTextDocument() {}, onDidCloseTextDocument() {}, onDidChangeWorkspaceFolders() {},
    onDidChangeConfiguration(fn) { workspace.reset = () => fn({ affectsConfiguration: () => true }); },
    onDidChangeTextDocument(fn) { workspace.change = document => fn({ document, contentChanges: [{}] }); },
    createFileSystemWatcher: () => ({ onDidChange() {}, onDidCreate() {}, onDidDelete() {} }),
    getWorkspaceFolder: () => folder, getConfiguration: () => ({ get: () => workspace.enabled }),
    findFiles: async () => [file],
    fs: { readFile: async () => Buffer.from('py_test(name="fast")\nfilegroup(name="data")\ntest_suite(name="all_tests")') }
  };
  const fixture = globalThis.controllerFixture = {
    workspace, tests: { createTestController: () => controller }, TestRunProfileKind: { Run: 2 },
    Range: class { constructor(line) { this.line = line; } },
    Location: class { constructor(uri, range) { Object.assign(this, { uri, range }); } },
    TestMessage: class { constructor(message) { this.message = message; } },
    execFile() {},
    async watchBuildEvents(accept) {
      return { args: ["--events"], stop: async () => { if (fixture.summary) accept(fixture.summary); } };
    },
    spawn(binary, args, options) {
      calls.push({ binary, args, options });
      const child = new EventEmitter();
      child.stdout = new PassThrough();
      child.stderr = new PassThrough();
      child.kill = signal => { log.push(signal); child.emit("close", null); };
      setImmediate(() => {
        if (fixture.onStart) fixture.onStart();
        else child.emit("close", fixture.exit ?? 0);
      });
      return child;
    }
  };
  const { registerTesting } = await import("data:text/javascript;base64," +
    Buffer.from(bundle.outputFiles[0].contents).toString("base64") + "#" + ++instance);
  registerTesting({ subscriptions: [] }, { bazel: async () => "verified path" });
  await controller.resolveHandler();
  const group = controller.items.get(file.toString());
  return { fixture, controller, group, file, workspace, calls, log, folder };
}

test("local discovery, suite failure location, excluded leaves and individual reruns", async () => {
  const { fixture, controller, group, file, calls, log, folder } = await editor();
  assert.deepEqual([...group.children.keys()], ["//pkg:fast", "//pkg:all_tests"]);
  assert.deepEqual(calls, []);
  const fast = group.children.get("//pkg:fast");
  const suite = group.children.get("//pkg:all_tests");
  fixture.summary = { type: "test", status: "FAILED", label: "//other:member", duration: 14 };
  fixture.exit = 3;
  await controller.run({ include: [group, suite], exclude: [fast] }, token());
  assert.deepEqual(calls, [{
    binary: "verified path", args: ["test", "--events", suite.id],
    options: { cwd: folder.uri.fsPath, shell: false, windowsHide: true, stdio: ["ignore", "pipe", "pipe"] }
  }]);
  const failure = log[2];
  assert.equal(failure[0], "failed");
  assert.equal(failure[1], suite.id);
  assert.match(failure[2].message, /\/\/other:member FAILED/);
  assert.equal(failure[2].location.uri, file);
  assert.equal(failure[2].location.range.line, 2);
  assert.equal(failure[3], 14);
  assert.equal(log.at(-1), "end");
  fixture.exit = 0;
  fixture.summary = undefined; // A user-owned BEP destination may leave only an exit status.
  await controller.run({ include: [suite] }, token());
  assert.deepEqual(log.at(-2).slice(0, 2), ["passed", suite.id]);
  assert.deepEqual(calls[0], calls[1]);
  fixture.exit = 1;
  fixture.summary = { type: "test", status: "FAILED_TO_BUILD", label: fast.id };
  await controller.run({ include: [fast] }, token());
  assert.deepEqual(log.at(-2).slice(0, 2), ["errored", fast.id]);
  assert.match(log.at(-2)[2].message, /FAILED_TO_BUILD/);
});

test("edits replace stale labels and a save can remove a pending test", async () => {
  const { controller, group, file, workspace, calls, log } = await editor();
  const doc = {
    uri: file, isDirty: true,
    getText: () => 'native.cc_test(name="new")',
    async save() { doc.getText = () => ""; workspace.change(doc); return true; }
  };
  workspace.textDocuments.push(doc);
  workspace.change(doc);
  assert.deepEqual([...group.children.keys()], ["//pkg:new"]);
  await controller.run({}, token());
  assert.deepEqual(log.at(-2), ["skipped", "//pkg:new"]);
  assert.deepEqual(calls, []);
  assert.equal(controller.items.size, 0);
  workspace.enabled = false;
  doc.getText = () => 'py_test(name="hidden")';
  workspace.reset();
  await controller.refreshHandler(token());
  assert.equal(controller.items.size, 0);
});

test("cancellation interrupts Banda, skips queued tests and ends the run", async () => {
  const { fixture, controller, calls, log } = await editor();
  const cancel = token();
  fixture.onStart = () => cancel.cancel();
  await controller.run({}, cancel);
  assert.equal(calls.length, 1);
  assert.deepEqual(log.slice(-4), ["SIGINT", ["skipped", "//pkg:fast"], ["skipped", "//pkg:all_tests"], "end"]);
});
