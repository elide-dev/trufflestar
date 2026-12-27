const vscode = require("vscode");
const assert = require("node:assert/strict");
const { setTimeout: delay } = require("node:timers/promises");

async function until(description, check) {
  for (let i = 0; i < 150; ++i) {
    const result = await check();
    if (result) return result;
    await delay(100);
  }
  throw Error("Timed out waiting for " + description);
}

exports.run = async function () {
  const folder = vscode.workspace.workspaceFolders[0];
  const helper = vscode.Uri.joinPath(folder.uri, "helpers.bzl");
  const build = vscode.Uri.joinPath(folder.uri, "BUILD.bazel");
  const doc = await vscode.workspace.openTextDocument(helper);
  const editor = await vscode.window.showTextDocument(doc);
  assert.equal(doc.languageId, "starlark");
  const ext = vscode.extensions.getExtension("elide.trufflestar");
  assert.ok(ext);
  await ext.activate();
  const hover = async (line = 2, character = 29, text = "files") => {
    const result = await vscode.commands.executeCommand("vscode.executeHoverProvider", helper, new vscode.Position(line, character));
    return result.some(h => h.contents.some(c => String(c.value ?? c).includes(text)));
  };
  await until("hover", hover);
  const definitions = await vscode.commands.executeCommand("vscode.executeDefinitionProvider", helper, new vscode.Position(2, 29));
  assert.ok(definitions.some(d => (d.range ?? d.targetSelectionRange).start.line === 1));
  const completions = await vscode.commands.executeCommand("vscode.executeCompletionItemProvider", helper, new vscode.Position(2, 30));
  assert.ok(completions.items.some(i => i.label === "local"));
  const original = doc.getText();
  const diagnostic = () => vscode.languages.getDiagnostics(helper).find(d => d.source === "trufflestar");
  assert.ok(await editor.edit(e => e.insert(new vscode.Position(3, 0), "broken = )\n")));
  await until("syntax diagnostic", () => diagnostic()?.range.start.line === 3);

  // Disable while a diagnostic is visible. The new client must pick up the unsaved
  // buffer, including edits made without any TruffleStar client attached.
  const settings = vscode.workspace.getConfiguration("trufflestar");
  const key = "languageServer.enabled";
  const previous = settings.inspect(key).workspaceValue;
  try {
    await settings.update(key, false, vscode.ConfigurationTarget.Workspace);
    await until("diagnostics cleared on disable", () => !diagnostic());
    assert.ok(await editor.edit(e => e.insert(new vscode.Position(3, 0), 'fresh = "reopened"\nagain = fresh\n')));
  } finally {
    await settings.update(key, previous, vscode.ConfigurationTarget.Workspace);
  }
  await until("diagnostic on edited line after re-enable", () => diagnostic()?.range.start.line === 5);
  assert.ok(await editor.edit(e => e.delete(new vscode.Range(5, 0, 6, 0))));
  await until("diagnostic recovery", () => !diagnostic());
  await until("hover on new binding", () => hover(4, 10, "reopened"));
  assert.ok(await editor.edit(e => e.delete(new vscode.Range(3, 0, 5, 0))));
  assert.equal(doc.getText(), original);
  await vscode.commands.executeCommand("trufflestar.restart");
  await until("hover after restart", hover);
  console.log("Verified hover, definitions, completion, diagnostics, disable, re-enable and restart");
  const stops = [];
  const exits = new Map();
  const stdout = new Map();
  const tracker = vscode.debug.registerDebugAdapterTrackerFactory("trufflestar", {
    createDebugAdapterTracker(session) {
      return { onDidSendMessage(message) {
        if (message.event === "exited") exits.set(session.id, message.body.exitCode);
        if (message.event === "stopped") stops.push({ session, body: message.body });
        if (message.event === "output" && message.body.category === "stdout") {
          stdout.set(session.id, (stdout.get(session.id) || "") + message.body.output);
        }
        if (message.event === "output" && message.body.category === "stderr") console.error(message.body.output.slice(0, 500));
      }};
    }
  });
  const point = new vscode.SourceBreakpoint(new vscode.Location(helper, new vscode.Position(1, 4)));
  vscode.debug.addBreakpoints([point]);
  const ended = new Set();
  const listener = vscode.debug.onDidTerminateDebugSession(session => ended.add(session.id));
  const expectExit = async (session, code) => {
    await until(session.name + " termination", () => ended.has(session.id));
    assert.equal(exits.get(session.id), code, session.name + " exit code");
  };
  try {
    await vscode.window.showTextDocument(await vscode.workspace.openTextDocument(build));
    assert.equal(await vscode.commands.executeCommand("trufflestar.debug"), true);
    const { session, body } = await until("breakpoint inside the loaded module", () => stops.shift());
    assert.equal(body.reason, "breakpoint");
    const thread = { threadId: body.threadId };
    const { stackFrames } = await session.customRequest("stackTrace", thread);
    assert.equal(stackFrames[0].line, 2);
    assert.equal(stackFrames[0].name, "emit");
    assert.ok(stackFrames[1].source.path.endsWith("BUILD.bazel"));
    const { scopes } = await session.customRequest("scopes", { frameId: stackFrames[0].id });
    const { variables } = await session.customRequest("variables", { variablesReference: scopes[0].variablesReference });
    assert.ok(variables.some(v => v.name === "name" && v.value.includes("alpha")));
    await session.customRequest("next", thread);
    assert.equal((await until("step over", () => stops.shift())).body.reason, "step");
    await session.customRequest("continue", thread);
    await expectExit(session, 0);
    console.log("Verified loaded .bzl breakpoint, frames, locals, stepping and exit");

    const cancel = vscode.Uri.joinPath(folder.uri, "cancel.star");
    await vscode.workspace.fs.writeFile(cancel, Buffer.from('fail("must not execute")\n'));
    try {
      assert.equal(await vscode.debug.startDebugging(folder, {
        type: "trufflestar", request: "launch", name: "Cancel", program: cancel.fsPath, stopOnEntry: true
      }), true);
      const entry = await until("stop on entry", () => stops.shift());
      assert.equal(entry.body.reason, "entry");
      const stack = await entry.session.customRequest("stackTrace", { threadId: entry.body.threadId });
      assert.equal(stack.stackFrames[0].source.name, "cancel.star");
      assert.equal(stack.stackFrames[0].line, 1);
      await vscode.debug.stopDebugging(entry.session);
      await expectExit(entry.session, 130);
    } finally { await vscode.workspace.fs.delete(cancel); }

    // Exercise the example from the README with workspace-relative loads and glob().
    const macro = vscode.Uri.joinPath(folder.uri, "examples", "macros", "catalog.bzl");
    const catalog = vscode.Uri.joinPath(folder.uri, "examples", "catalog", "BUILD.bazel");
    const source = (await vscode.workspace.openTextDocument(macro)).getText().split("\n");
    const line = source.findIndex(text => text.trim().startsWith("options = options or"));
    assert.notEqual(line, -1);
    const macroPoint = new vscode.SourceBreakpoint(new vscode.Location(macro, new vscode.Position(line, 4)));
    vscode.debug.addBreakpoints([macroPoint]);
    try {
      assert.equal(await vscode.debug.startDebugging(folder, {
        type: "trufflestar", request: "launch", name: "Catalog", program: catalog.fsPath, cwd: folder.uri.fsPath
      }), true);
      const second = await until("catalog macro breakpoint", () => stops.shift());
      assert.equal(second.body.reason, "breakpoint");
      await second.session.customRequest("continue", { threadId: second.body.threadId });
      await expectExit(second.session, 0);
      assert.equal(exits.size, 3);
      console.log("Verified entry, cancellation and a clean catalog launch");
    } finally { vscode.debug.removeBreakpoints([macroPoint]); }

    const directory = vscode.Uri.joinPath(folder.uri, "typed");
    const defs = vscode.Uri.joinPath(directory, "defs.bzl");
    const entry = vscode.Uri.joinPath(directory, "BUILD.bazel");
    await vscode.workspace.fs.createDirectory(directory);
    const typedPoint = new vscode.SourceBreakpoint(new vscode.Location(defs, new vscode.Position(3, 4)));
    try {
      await vscode.workspace.fs.writeFile(entry, Buffer.from('load(":defs.bzl", "emit")\nemit("café")\n'));
      await vscode.workspace.fs.writeFile(defs, Buffer.from([
        "def emit(name: str):",
        "    def values(): return list(set([name, name]))",
        "    group = struct(files = depset(values()))",
        "    print(group.files.to_list()[0])",
        ""
      ].join("\n")));
      vscode.debug.addBreakpoints([typedPoint]);
      assert.equal(await vscode.debug.startDebugging(folder, {
        type: "trufflestar", request: "launch", name: "Typed macro",
        program: entry.fsPath, cwd: folder.uri.fsPath, typeSyntax: true
      }), true);
      const pause = await until("typed macro breakpoint", () => stops.shift());
      assert.equal(pause.body.reason, "breakpoint");
      const paused = await pause.session.customRequest("stackTrace", { threadId: pause.body.threadId });
      const scope = await pause.session.customRequest("scopes", { frameId: paused.stackFrames[0].id });
      const values = await pause.session.customRequest("variables", { variablesReference: scope.scopes[0].variablesReference });
      assert.ok(values.variables.some(v => v.name === "group" && v.value === "struct(1)"));
      await pause.session.customRequest("continue", { threadId: pause.body.threadId });
      await expectExit(pause.session, 0);
      assert.equal(stdout.get(pause.session.id), "café\n");
      console.log("Verified typed module, nested closure, set, struct, depset and one framed print");
    } finally {
      vscode.debug.removeBreakpoints([typedPoint]);
      await vscode.workspace.fs.delete(directory, { recursive: true });
    }
  } finally {
    vscode.debug.removeBreakpoints([point]);
    const session = vscode.debug.activeDebugSession;
    if (session?.type === "trufflestar") await vscode.debug.stopDebugging(session);
    listener.dispose();
    tracker.dispose();
  }
  await require("./host-navigation.cjs").run(vscode, folder, until);
  await require("./host-ui.cjs").run(vscode, folder, until);
  await require("./host-testing.cjs").run(vscode, folder, until);
  await require("./host-build.cjs").run(vscode, folder, until);
};
