import { execFileSync, spawnSync } from "node:child_process";
import { cpSync, existsSync, mkdtempSync, mkdirSync, rmSync, writeFileSync } from "node:fs";
import { join, resolve } from "node:path";
import { tmpdir } from "node:os";

const [vsix, ...extra] = process.argv.slice(2);
if (extra.length || (vsix && process.env.TRUFFLESTAR_TEST_EXTENSION)) {
  throw Error("Specify a single VSIX or set TRUFFLESTAR_TEST_EXTENSION to a development directory");
}
const desktop = process.platform === "darwin"
  ? "/Applications/Visual Studio Code.app/Contents/MacOS/Code" : "/usr/share/code/code";
const code = process.env.VSCODE_EXECUTABLE || (existsSync(desktop) ? desktop : "code");
// Exercise Bazel's raw-byte filenames alongside VS Code's Unicode URIs.
const tmp = mkdtempSync(join(tmpdir(), process.env.BANDA_TEST_BUILD_DEBUG === "1" ? "trufflestar démo " : "trufflestar host "));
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
  let extension = resolve(env.TRUFFLESTAR_TEST_EXTENSION || ".");
  let tests = resolve("test/host.cjs");
  const passed = join(tmp, "passed");
  if (vsix) {
    // Load the shipped files in an isolated development host. The editor
    // can see neither an installed copy nor dependencies from node_modules.
    const jar = env.JAVA_HOME ? join(env.JAVA_HOME, "bin", process.platform === "win32" ? "jar.exe" : "jar") : "jar";
    execFileSync(jar, ["--extract", "--file", resolve(vsix), "extension/"], { cwd: tmp });
    extension = join(tmp, "extension");
    const suite = join(tmp, "suite.cjs");
    writeFileSync(suite, `exports.run = async () => {
  const fs = require("node:fs");
  const ext = require("vscode").extensions.getExtension("elide.trufflestar");
  if (!ext || fs.realpathSync(ext.extensionPath) !== fs.realpathSync(${JSON.stringify(extension)})) {
    throw Error("The editor did not load the packaged TruffleStar extension");
  }
  await require(${JSON.stringify(tests)}).run();
  fs.writeFileSync(${JSON.stringify(passed)}, "ok");
};\n`);
    tests = suite;
  }
  const args = [
    "--hidden-window", "--disable-workspace-trust", "--disable-telemetry", "--disable-updates", "--disable-crash-reporter",
    "--disable-extensions", "--skip-welcome", "--skip-release-notes", "--skip-add-to-recently-opened",
    "--user-data-dir=" + join(tmp, "profile"), "--extensions-dir=" + join(tmp, "extensions"),
    "--extensionDevelopmentPath=" + extension, "--extensionTestsPath=" + tests
  ];
  if (vsix && process.platform === "linux" && env.GITHUB_ACTIONS === "true") {
    // The extracted Electron archive has no system-installed sandbox helper.
    args.push("--no-sandbox", "--disable-gpu", "--disable-dev-shm-usage");
  }
  if (env.VSCODE_BAZEL_EXTENSION) {
    writeFileSync(join(folder, ".bazelrc"), "startup --max_idle_secs=5\n");
    // With a real binary, also cover the shared setup offered by
    // "Use Banda and TruffleStar Language Support" in a disposable workspace.
    if (env.BANDA_TEST_BINARY) {
      mkdirSync(join(folder, ".vscode"));
      writeFileSync(join(folder, ".vscode", "settings.json"), JSON.stringify({
        "bazel.executable": resolve(env.BANDA_TEST_BINARY), "bazel.languageSupport.enable": false
      }));
    }
    args.push("--extensionDevelopmentPath=" + resolve(env.VSCODE_BAZEL_EXTENSION));
  }
  const status = spawnSync(code, [...args, folder], { env, stdio: "inherit", timeout: 90000 });
  if (status.error) throw status.error;
  if (status.status !== 0) throw Error("VS Code integration tests exited " + status.status);
  if (vsix && !existsSync(passed)) throw Error("VS Code exited before the packaged host tests finished");
} finally {
  rmSync(tmp, { recursive: true, force: true, maxRetries: 3 });
}
