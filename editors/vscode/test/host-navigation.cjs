const assert = require("node:assert/strict");

exports.run = async function (vscode, folder, until) {
  const { commands, workspace, Uri, Position } = vscode;
  const catalog = Uri.joinPath(folder.uri, "examples", "catalog", "BUILD.bazel");
  const macros = Uri.joinPath(folder.uri, "examples", "macros", "catalog.bzl");
  const build = await workspace.openTextDocument(catalog);
  const source = await workspace.openTextDocument(macros);
  const destination = source.positionAt(source.getText().indexOf("doc_group("));
  async function check(doc, position, uri, target) {
    await until("definition in " + uri.path, async () => {
      const definitions = await commands.executeCommand("vscode.executeDefinitionProvider", doc.uri, position);
      return definitions.some(d => (d.uri ?? d.targetUri).toString() === uri.toString() &&
        (d.range ?? d.targetSelectionRange).start.isEqual(target));
    });
  }
  await check(build, new Position(0, 12), macros, new Position(0, 0));
  for (const expression of ["group =", "doc_group", "group("]) {
    const at = build.getText().indexOf(expression);
    assert.ok(at >= 0);
    await check(build, build.positionAt(at + 2), macros, destination);
  }

  const file = Uri.joinPath(folder.uri, "navigation.bzl");
  await workspace.fs.writeFile(file, Buffer.from('labels = ["//examples/catalog:manual"]\n'));
  try {
    const doc = await workspace.openTextDocument(file);
    const start = doc.getText().indexOf("manual");
    const position = doc.positionAt(start + 2);
    const target = build.positionAt(build.getText().indexOf("group("));
    await check(doc, position, catalog, target);
    const list = await commands.executeCommand("vscode.executeCompletionItemProvider", file, position, ":");
    const item = list.items.find(i => i.label === "manual" && i.detail === "group target");
    assert.ok(item, "complete a target from the indexed BUILD file");
    const range = item.range.replacing ?? item.range;
    assert.equal(doc.getText(range), "manual", "replace the target, preserving the package and quotes");
    console.log("Verified load paths, symbol aliases, references, BUILD target definitions and label completion");
  } finally {
    await workspace.fs.delete(file);
  }
};
