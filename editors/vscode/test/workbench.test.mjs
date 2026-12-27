import assert from "node:assert/strict";
import test from "node:test";
import { build } from "esbuild";

test("the status button and action menu reflect the active file, server and workspace", async t => {
  let changed, options, items, selection;
  const executed = [];
  const status = { show() { this.visible = true; }, hide() { this.visible = false; } };
  const window = {
    createStatusBarItem() { return status; },
    onDidChangeActiveTextEditor(fn) { changed = fn; },
    async showQuickPick(list, opts) {
      items = new Map(list.filter(i => i.command).map(i => [i.command, i]));
      options = opts;
      return items.get(selection);
    }
  };
  const folder = { name: "catalog" };
  const workspace = { workspaceFolders: [folder], getWorkspaceFolder: () => workspace.workspaceFolders[0] };
  const commands = { executeCommand: id => executed.push(id) };
  globalThis.testWorkbench = { commands, window, workspace };
  t.after(() => { delete globalThis.testWorkbench; });
  const result = await build({
    entryPoints: ["src/workbench.ts"], bundle: true, write: false, format: "esm", platform: "node",
    plugins: [{
      name: "editor",
      setup(api) {
        api.onResolve({ filter: /^vscode$/ }, () => ({ path: "editor", namespace: "stub" }));
        api.onLoad({ filter: /.*/, namespace: "stub" }, () => ({
          contents: `export const { commands, window, workspace } = globalThis.testWorkbench;
            export const StatusBarAlignment = { Right: 2 }, QuickPickItemKind = { Separator: -1 };`
        }));
      }
    }]
  });
  const { Workbench } = await import("data:text/javascript;base64," + Buffer.from(result.outputFiles[0].contents).toString("base64"));
  const ui = new Workbench({ subscriptions: [] });
  const open = (fileName, languageId) => {
    window.activeTextEditor = { document: { languageId, fileName, uri: { fsPath: fileName, scheme: "file" } } };
    changed();
  };
  assert.equal(status.visible, false);
  open("BUILD.bazel", "bazel");
  assert.equal(status.visible, true);
  assert.equal(status.command, "trufflestar.setup");
  for (const [state, icon] of [["starting", "sync~spin"], ["failed", "warning"], ["stopped", "warning"], ["ready", "star-full"]]) {
    ui.setService(state);
    assert.ok(status.text.includes(icon));
    assert.ok(status.accessibilityInformation.label.includes(state));
  }
  await ui.pick(async () => false);
  assert.ok(options.title.includes(folder.name));
  assert.equal(items.get("debug").description, "BUILD.bazel");
  assert.match(items.get("debugBazel").label, /Debug Build/);
  assert.match(items.get("checkWorkspace").label, /Check Workspace/);
  assert.equal(items.get("restart").description, "ready");
  assert.match(items.get("mcp").label, /Enable/);
  assert.deepEqual(executed, [], "dismissing the menu must do nothing");

  open("MODULE.bazel", "starlark");
  ui.setService("disabled");
  selection = "settings";
  await ui.pick(async () => true);
  assert.equal(items.has("restart"), false);
  assert.equal(items.has("debug"), false);
  assert.match(items.get("mcp").label, /Remove/);
  assert.deepEqual(executed, ["trufflestar.settings"]);

  workspace.workspaceFolders = [];
  open("README.md", "markdown");
  await ui.pick(() => assert.fail("No folder should be inspected"));
  assert.equal(status.visible, false);
  for (const command of ["mcp", "build", "test", "configureBazel", "debugBazel", "checkWorkspace"]) assert.equal(items.has(command), false);
});
