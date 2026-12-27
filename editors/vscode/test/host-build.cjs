const { mkdir, writeFile } = require("node:fs/promises");
const { join } = require("node:path");
const assert = require("node:assert/strict");

exports.run = async function (vscode, folder, until) {
  const path = process.env.BANDA_TEST_BINARY;
  if (process.env.BANDA_TEST_BUILD_DEBUG !== "1") return;
  assert.ok(path, "BANDA_TEST_BUILD_DEBUG requires BANDA_TEST_BINARY");
  const { debug, Uri, Position, SourceBreakpoint, Location } = vscode;
  const root = folder.uri.fsPath;
  const pkg = join(root, "build_debug");
  await mkdir(pkg);
  await mkdir(join(root, "debug_tools"));
  await writeFile(join(root, "debug_tools", "MODULE.bazel"), 'module(name = "bazel_tools")\n');
  await writeFile(join(root, ".bazelrc"), [
    'startup --batch',
    'common --lockfile_mode=off --repository_disable_download --incompatible_autoload_externally=',
    'common --override_repository=bazel_tools=debug_tools',
    'build --host_platform=//build_debug:local --platforms=//build_debug:local',
    ''
  ].join("\n"));
  await writeFile(join(pkg, "BUILD.bazel"), [
    'load(":macro.bzl", "declare")',
    'declare("target")',
    'platform(name = "local")',
    ''
  ].join("\n"));
  const helper = Uri.file(join(pkg, "macro.bzl"));
  await writeFile(helper.fsPath, [
    'def declare(name):',
    '    targets = set([name])',
    '    native.filegroup(name = list(targets)[0], srcs = [])',
    ''
  ].join("\n"));
  const stops = [];
  const order = [];
  const ended = new Set();
  const exits = new Map();
  const settings = vscode.workspace.getConfiguration("trufflestar", folder.uri);
  const previous = settings.inspect("bandaPath").workspaceValue;
  await settings.update("bandaPath", path, vscode.ConfigurationTarget.Workspace);
  const listener = debug.onDidTerminateDebugSession(session => ended.add(session.id));
  const tracker = debug.registerDebugAdapterTrackerFactory("trufflestar-build", {
    createDebugAdapterTracker(session) {
      return { onDidSendMessage(message) {
        if (message.command === "next") order.push("next");
        if (message.event === "stopped") {
          order.push(message.body.reason);
          stops.push({ session, body: message.body });
        }
        if (message.event === "exited") exits.set(session.id, message.body.exitCode);
      }};
    }
  });
  const point = new SourceBreakpoint(new Location(helper, new Position(1, 4)));
  debug.addBreakpoints([point]);
  try {
    const config = {
      name: "Banda build", type: "trufflestar-build", request: "launch",
      allowNetworkDebugger: true, target: "//build_debug:target"
    };
    assert.equal(await debug.startDebugging(folder, config), true);
    const { session, body } = await until("Banda macro breakpoint", () => stops.shift());
    const thread = { threadId: body.threadId };
    const stack = await session.customRequest("stackTrace", thread);
    const { scopes } = await session.customRequest("scopes", { frameId: stack.stackFrames[0].id });
    const { variables } = await session.customRequest("variables", { variablesReference: scopes[0].variablesReference });
    assert.ok(variables.some(v => v.name === "name" && v.value === "target"));
    assert.equal(stack.stackFrames[0].source.path, helper.fsPath);
    assert.equal(stack.stackFrames[0].line, 2);
    assert.ok(stack.stackFrames[0].source.path.endsWith("macro.bzl"));
    assert.ok(stack.stackFrames.some(f => f.source.path.endsWith("BUILD.bazel")));
    await session.customRequest("next", thread);
    const after = await until("next Starlark statement under Bazel", () => stops.shift());
    const stepped = await session.customRequest("stackTrace", { threadId: after.body.threadId });
    assert.equal(stepped.stackFrames[0].line, 3);
    assert.deepEqual(order, ["breakpoint", "next", "step"]);
    const local = await session.customRequest("scopes", { frameId: stepped.stackFrames[0].id });
    const updated = await session.customRequest("variables", { variablesReference: local.scopes[0].variablesReference });
    const targets = updated.variables.find(v => v.name === "targets");
    assert.ok(targets?.variablesReference > 0);
    const elements = await session.customRequest("variables", { variablesReference: targets.variablesReference });
    assert.ok(elements.variables.some(v => v.value.includes("target")));
    await session.customRequest("continue", thread);
    await until("Banda build completion", () => ended.has(session.id));
    assert.equal(exits.get(session.id), 0);
    console.log("Verified native Banda build, macro breakpoint, BUILD frame, children and stepping");

    assert.equal(await debug.startDebugging(folder, { ...config, name: "Cancel Banda build" }), true);
    const cancelled = await until("breakpoint on second build", () => stops.shift());
    await debug.stopDebugging(cancelled.session);
    await until("interrupted build", () => ended.has(cancelled.session.id));
    console.log("Verified cancellation of a paused Banda build");
  } finally {
    debug.removeBreakpoints([point]);
    if (debug.activeDebugSession?.type === "trufflestar-build") await debug.stopDebugging(debug.activeDebugSession);
    listener.dispose();
    tracker.dispose();
    await settings.update("bandaPath", previous, vscode.ConfigurationTarget.Workspace);
  }
};
