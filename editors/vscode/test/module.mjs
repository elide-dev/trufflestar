import { mkdtempSync, readFileSync, rmSync } from "node:fs";
import { createRequire } from "node:module";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { compileFunction } from "node:vm";
import { bundle } from "../scripts/elide.mjs";

const require = createRequire(import.meta.url);
const compiled = new Map();

// Compile once per entry and set of externals. Each test gets a fresh module
// and its own VS Code API, without modifying the Node module cache.
export function load(source, mocks = {}, define = {}) {
  const external = Object.keys(mocks);
  const key = JSON.stringify([source, external, define]);
  if (!compiled.has(key)) {
    const tmp = mkdtempSync(join(tmpdir(), "trufflestar-module-"));
    try {
      const file = bundle(source, tmp, { external, define });
      compiled.set(key, compileFunction(readFileSync(file, "utf8"),
        ["exports", "require", "module"], { filename: file }));
    } finally {
      rmSync(tmp, { recursive: true, force: true });
    }
  }
  const module = { exports: {} };
  compiled.get(key)(module.exports, id => Object.hasOwn(mocks, id) ? mocks[id] : require(id), module);
  return module.exports;
}
