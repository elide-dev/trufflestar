const assert = require("node:assert/strict");
const { mkdir, readFile, writeFile } = require("node:fs/promises");
const { join } = require("node:path");

// Invoked only in the disposable scripts/test-host.mjs workspace.
exports.run = async function (vscode, folder, until) {
  const { commands, workspace, window, ConfigurationTarget } = vscode;
  const root = folder.uri.fsPath;
  const file = vscode.Uri.joinPath(folder.uri, "checks", "BUILD");
  await mkdir(join(root, "checks"));
  await writeFile(file.fsPath, 'filegroup(name="data")\ntest_suite(name="one")\ntest_suite(name="more")\n');
  const doc = await workspace.openTextDocument(file);
  const editor = await window.showTextDocument(doc, { preview: false });
  const config = workspace.getConfiguration("trufflestar", folder.uri);
  const update = (key, value) => config.update(key, value, ConfigurationTarget.Workspace);
  const previous = config.inspect("testExplorer").workspaceValue;
  const previousPath = config.inspect("bandaPath").workspaceValue;
  const indexed = async () => (await commands.executeCommand("vscode.testing.getTestsInFile", file))
    .filter(parts => parts[0] === "trufflestar" && parts.length === 3).map(parts => parts[2]).sort();
  try {
    await update("testExplorer", true);
    await until("test discovery", async () => (await indexed()).length === 2);
    assert.deepEqual(await indexed(), ["//checks:more", "//checks:one"]);
    assert.ok(await editor.edit(edit => edit.replace(doc.lineAt(1).range, 'test_suite(name="two")')));
    await until("test after edit", async () => (await indexed()).includes("//checks:two"));
    assert.deepEqual(await indexed(), ["//checks:more", "//checks:two"]);
    if (process.platform !== "win32") {
      const bin = join(root, "test runner");
      await writeFile(bin, [
        "#!/bin/sh",
        'if [ "$1" = --version ]; then echo "bazel 9.4.0-trufflestar.7"; exit 0; fi',
        '[ "$1" = test ] || exit 1',
        'for label do :; done',
        'echo "$label" >> test-runs'
      ].join("\n"), { mode: 0o755 });
      await update("bandaPath", bin);
      editor.selection = new vscode.Selection(1, 2, 1, 2);
      const runs = async () => (await readFile(join(root, "test-runs"), "utf8").catch(() => "")).trim().split("\n").filter(Boolean);
      await commands.executeCommand("testing.runAtCursor");
      await until("Run Test at Cursor", async () => (await runs()).length === 1);
      assert.equal(doc.isDirty, false);
      await commands.executeCommand("testing.reRunLastRun");
      await until("Rerun Last Run", async () => (await runs()).length === 2);
      assert.deepEqual(await runs(), ["//checks:two", "//checks:two"]);
    }
    await update("testExplorer", false);
    await until("test explorer disabled", async () => (await indexed()).length === 0);
    console.log("Verified Test Explorer discovery, edits and settings" +
      (process.platform === "win32" ? "" : ", Run at Cursor and rerun"));
  } finally {
    await update("bandaPath", previousPath);
    await update("testExplorer", previous);
  }
};
