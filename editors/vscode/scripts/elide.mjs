import { execFileSync } from "node:child_process";
import { readFileSync } from "node:fs";
import { basename, extname, join } from "node:path";

const elide = process.env.ELIDE || "elide";
const pins = new URL("../../../tools/elide-release.json", import.meta.url);
const { version: release } = JSON.parse(readFileSync(pins, "utf8"));
const version = execFileSync(elide, ["--version"], { encoding: "utf8" }).trim();
if (version.split("+")[0] !== release) {
  throw new Error(`Expected Elide ${release} with the web component, found ${version}`);
}

// Keep the package and the module fixtures on exactly the same compiler.
export function bundle(source, out, { external = [], define = {}, minify = false } = {}) {
  execFileSync(elide, [
    "bundle", "--format", "cjs", "--platform", "node", "--sourcemap", "none",
    minify ? "--minify" : "--no-minify",
    // A separate @scope/name argument would be read as a response file.
    ...external.map(name => "--external=" + name),
    ...Object.entries(define).flatMap(([name, value]) => ["--define", name + "=" + value]),
    "-o", out, source
  ], { stdio: ["ignore", "ignore", "inherit"] });
  return join(out, basename(source, extname(source)) + ".cjs");
}
