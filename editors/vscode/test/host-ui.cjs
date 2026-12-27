const assert = require("node:assert/strict");
const { mkdir, writeFile, readFile, realpath } = require("node:fs/promises");
const { join } = require("node:path");

// Run in the disposable workspace created by scripts/test-host.mjs.
exports.run = async function (vscode, folder, until) {
  const { workspace, window, tasks, commands, ConfigurationTarget } = vscode;
  const root = folder.uri.fsPath;
  const config = workspace.getConfiguration("trufflestar", folder.uri);
  const directory = join(root, "app");
  await mkdir(directory);
  const file = vscode.Uri.file(join(directory, "BUILD.bazel"));
  await writeFile(file.fsPath, [
    '# ignored(name = "in_a_comment")',
    'filegroup(name = "data", srcs = [])',
    'test_suite(',
    '    name = "smoke",',
    '    tests = [],',
    ')',
    'filegroup(name = "other" + "_suffix")',
    'platform(name = "local")',
    ''
  ].join("\n"));
  const doc = await workspace.openTextDocument(file);
  const editor = await window.showTextDocument(doc, { preview: false });
  const own = async () => (await commands.executeCommand("vscode.executeCodeLensProvider", file, 30))
    .filter(l => l.command?.command === "trufflestar.target");
  const run = lens => commands.executeCommand(lens.command.command, ...lens.command.arguments);
  const update = (key, value) => config.update(key, value, ConfigurationTarget.Workspace);
  const previous = config.inspect("targetCodeLens").workspaceValue;
  const previousPath = config.inspect("bandaPath").workspaceValue;
  const completed = [];
  const listener = tasks.onDidEndTaskProcess(e => {
    if (e.execution.task.source === "Banda") completed.push(e);
  });
  try {
    const other = vscode.extensions.getExtension("bazelbuild.vscode-bazel");
    assert.equal((await own()).length, other ? 0 : 7, "avoid duplicate CodeLens providers");
    await update("targetCodeLens", "off");
    assert.equal((await own()).length, 0);
    await update("targetCodeLens", "always");
    const all = await own();
    assert.deepEqual(all.map(l => [l.range.start.line, l.command.tooltip]), [
      [1, "Build //app:data"], [1, "Copy //app:data"],
      [2, "Build //app:smoke"], [2, "Test //app:smoke"], [2, "Copy //app:smoke"],
      [7, "Build //app:local"], [7, "Copy //app:local"]
    ]);
    console.log("Verified inline BUILD actions and CodeLens settings");

    if (process.platform === "win32") return;
    const bin = join(root, "test tools", "bazel");
    await mkdir(join(root, "test tools"));
    await writeFile(bin, [
      "#!/bin/sh",
      'if [ "$1" = --version ]; then echo "bazel 9.4.0-trufflestar.7"; exit 0; fi',
      'printf "%s\\n" "$PWD" "$@" >> invocations',
      '[ "$1" = test ] && exit 3',
      'exit 0'
    ].join("\n"), { mode: 0o755 });
    await update("bandaPath", bin);
    // A stale lens must never run a different label from the edited document.
    assert.ok(await editor.edit(edit => edit.insert(new vscode.Position(0, 0), "# changed\n")));
    await run(all[0]);
    const fresh = await own();
    const execute = async (lens, exitCode) => {
      await run(lens);
      const event = await until("Banda task " + lens.command.tooltip, () => completed.shift());
      assert.equal(event.exitCode, exitCode, lens.command.tooltip);
    };
    await execute(fresh[0], 0);
    assert.equal(doc.isDirty, false);
    await window.showTextDocument(await workspace.openTextDocument(vscode.Uri.joinPath(folder.uri, "helpers.bzl")));
    await execute(fresh[3], 3);
    const args = (await readFile(join(root, "invocations"), "utf8")).trim().split("\n");
    assert.equal(args.length, 6);
    for (const path of [args[0], args[3]]) assert.equal(await realpath(path), await realpath(root));
    assert.deepEqual([args[1], args[2], args[4], args[5]], ["build", "//app:data", "test", "//app:smoke"]);
    console.log("Verified saved edits, stale actions, tab changes, task arguments and failure exit codes");

    // A locally supplied native build can run the very same lens offline.
    if (process.env.BANDA_TEST_BINARY) {
      const tools = join(root, "tools");
      await mkdir(tools);
      await writeFile(join(tools, "MODULE.bazel"), 'module(name = "bazel_tools")\n');
      await writeFile(join(root, ".bazelrc"), [
        'startup --batch',
        'common --lockfile_mode=off --repository_disable_download --incompatible_autoload_externally=',
        'common --override_repository=bazel_tools=tools',
        'build --host_platform=//app:local --platforms=//app:local',
        'build --build_event_json_file=build.jsonl',
        ''
      ].join("\n"));
      await update("bandaPath", process.env.BANDA_TEST_BINARY);
      await execute(fresh[0], 0);
      const events = (await readFile(join(root, "build.jsonl"), "utf8")).trim().split("\n").map(line => JSON.parse(line));
      assert.ok(events.some(e => e.id?.targetCompleted?.label === "//app:data" && e.completed?.success));
      console.log("Verified a successful //app:data build with native Banda and real build events");
    }
  } finally {
    listener.dispose();
    await update("bandaPath", previousPath);
    await update("targetCodeLens", previous);
  }
};
