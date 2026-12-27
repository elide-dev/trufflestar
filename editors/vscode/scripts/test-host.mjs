import { spawnSync } from "node:child_process";
import { cpSync, mkdtempSync, mkdirSync, rmSync, writeFileSync } from "node:fs";
import { join, resolve } from "node:path";
import { tmpdir } from "node:os";

const code = process.env.VSCODE_EXECUTABLE || (process.platform === "darwin"
  ? "/Applications/Visual Studio Code.app/Contents/MacOS/Code" : "code");
const tmp = mkdtempSync(join(tmpdir(), "trufflestar host "));
try {
  const folder = join(tmp, "workspace");
  mkdirSync(folder);
  writeFileSync(join(folder, "MODULE.bazel"), 'module(name = "editor_test")\n');
  writeFileSync(join(folder, "BUILD.bazel"), 'load(":helpers.bzl", "emit")\nemit("alpha")\n');
  writeFileSync(join(folder, "helpers.bzl"),
    'def emit(name):\n    local = name + "_files"\n    native.filegroup(name = local, srcs = [])\n');
  for (const pkg of ["catalog", "macros"]) {
    cpSync(resolve("../../examples", pkg), join(folder, "examples", pkg), { recursive: true });
  }
  const env = { ...process.env };
  delete env.ELECTRON_RUN_AS_NODE;
  delete env.VSCODE_IPC_HOOK_CLI;
  const args = [
    "--hidden-window", "--disable-workspace-trust", "--disable-telemetry", "--disable-updates",
    "--disable-extensions", "--skip-welcome", "--skip-release-notes", "--skip-add-to-recently-opened",
    "--user-data-dir=" + join(tmp, "profile"), "--extensions-dir=" + join(tmp, "extensions"),
    "--extensionDevelopmentPath=" + resolve(env.TRUFFLESTAR_TEST_EXTENSION || "."), "--extensionTestsPath=" + resolve("test/host.cjs")
  ];
  if (env.VSCODE_BAZEL_EXTENSION) args.push("--extensionDevelopmentPath=" + resolve(env.VSCODE_BAZEL_EXTENSION));
  const status = spawnSync(code, [...args, folder], { env, stdio: "inherit", timeout: 90000 });
  if (status.error) throw status.error;
  if (status.status !== 0) throw Error("VS Code integration tests exited " + status.status);
} finally {
  rmSync(tmp, { recursive: true, force: true, maxRetries: 3 });
}
