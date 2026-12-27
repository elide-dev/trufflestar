import { execFileSync } from "node:child_process";
import { copyFile, mkdir, rm } from "node:fs/promises";
import { fileURLToPath } from "node:url";
import { build } from "esbuild";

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
await build({
  entryPoints: ["src/extension.ts"], bundle: true, outfile: "out/extension.cjs",
  external: ["vscode"], platform: "node", target: "node20", format: "cjs",
  legalComments: "inline", minify: true
});
await import("./notices.mjs");
