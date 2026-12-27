import { execFileSync } from "node:child_process";
import { copyFile, mkdir, rm } from "node:fs/promises";
import { fileURLToPath } from "node:url";
import { bundle } from "./elide.mjs";

process.chdir(fileURLToPath(new URL("../", import.meta.url)));
const root = fileURLToPath(new URL("../../../", import.meta.url));
const jar = "trufflestar_dap_deploy.jar";
execFileSync(process.env.BAZEL || "bazel", [
  "--nohome_rc", "build", "--config=local", "//:" + jar, "//:trufflestar_dap"
], { cwd: root, stdio: "inherit" });
await rm("out", { recursive: true, force: true });
await mkdir(root + "dist", { recursive: true });
await mkdir("out", { recursive: true });
await copyFile(root + "bazel-bin/" + jar, "out/servers.jar");
for (const file of ["LICENSE", "LICENSE-MIT", "LICENSE-APACHE", "NOTICE"]) {
  await copyFile(root + file, file);
}
bundle("src/extension.ts", "out", { external: ["vscode"], minify: true });
await import("./notices.mjs");
