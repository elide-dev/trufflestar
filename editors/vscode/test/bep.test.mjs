import assert from "node:assert/strict";
import { appendFile, mkdtemp, readFile, rm, stat, writeFile } from "node:fs/promises";
import { dirname, join } from "node:path";
import { tmpdir } from "node:os";
import test from "node:test";
import { setTimeout as wait } from "node:timers/promises";
import { build } from "esbuild";

const bundle = await build({
  entryPoints: ["src/bep.ts"], platform: "node", format: "esm", bundle: true, write: false
});
const { BuildEvents, watchBuildEvents } = await import("data:text/javascript;base64," +
  Buffer.from(bundle.outputFiles[0].contents).toString("base64"));

const progress = stderr => JSON.stringify({ progress: { stderr } });
const summary = JSON.stringify({
  id: { testSummary: { label: "//app:smoke" } },
  testSummary: { overallStatus: "FAILED", totalRunDurationMillis: "180",
    failed: [{uri: "file:///elsewhere/test.log"}] }
});

test("BEP progress spans UTF-8 chunks and JSON records, even with ANSI output", () => {
  const out = [];
  const reader = new BuildEvents(e => out.push(e));
  const records = [
    progress("\x1b[31mERROR: \x1b[0mapp with space/BUILD.bazel:3:5: expected "),
    progress("λ\nWARNING: C:\\src\\BUILD:7: deprecated\r\n"),
    JSON.stringify({ progress: { stdout: "app/Main.java:42: error: unknown name" } }),
    summary
  ];
  for (const byte of Buffer.from(records.join("\n"))) reader.push(Buffer.from([byte]));
  reader.finish();
  assert.deepEqual(out, [
    { type: "diagnostic", file: "app with space/BUILD.bazel", line: 3, column: 5,
      warning: false, message: "expected λ" },
    { type: "diagnostic", file: "C:\\src\\BUILD", line: 7, column: 1,
      warning: true, message: "deprecated" },
    { type: "test", label: "//app:smoke", status: "FAILED", duration: 180, message: "file:///elsewhere/test.log" },
    { type: "diagnostic", file: "app/Main.java", line: 42, column: 1, warning: false, message: "unknown name" }
  ]);
});

test("BEP reader skips malformed lines and resumes after oversized events", () => {
  const out = [];
  const reader = new BuildEvents(e => out.push(e));
  reader.push(Buffer.from("null\nBAD\n" + "x".repeat(2 ** 20 + 1)));
  reader.push(Buffer.from(summary + "\n" + progress("ERROR: BUILD:0: invalid\n") + "\n" + summary));
  reader.finish();
  assert.deepEqual(out.map(e => e.status), ["FAILED"]);
});

test("BEP watching streams while running, drains the final fragment and deletes only its output", async () => {
  const out = [];
  const watch = await watchBuildEvents(e => out.push(e));
  const prefix = "--default_override=0:always=--build_event_json_file=";
  assert.ok(watch.args[0].startsWith(prefix));
  const file = watch.args[0].slice(prefix.length);
  try {
    await writeFile(file, progress("ERROR: BUILD:1: expected name\n") + "\n");
    for (let tries = 0; !out.length && tries < 100; ++tries) await wait(30);
    assert.equal(out[0]?.message, "expected name");
    await appendFile(file, summary);
  } finally {
    await Promise.all([watch.stop(), watch.stop()]);
  }
  assert.deepEqual(out.map(e => e.type), ["diagnostic", "test"]);
  await assert.rejects(stat(dirname(file)), { code: "ENOENT" });
});

test("preserve explicit and imported BEP destinations without reading or deleting them", async () => {
  const root = await mkdtemp(join(tmpdir(), "editor events "));
  try {
    const user = join(root, "events");
    await writeFile(user, summary);
    const unexpected = () => assert.fail("read someone else's BEP file");
    const cli = await watchBuildEvents(unexpected, root, ["test", "--build_event_json_file", user]);
    assert.deepEqual(cli.args, []);
    await cli.stop();
    await writeFile(join(root, ".bazelrc"), "try-import %workspace%/user.bazelrc\n");
    await writeFile(join(root, "user.bazelrc"), "always --build_event_json_file=events\n");
    const imported = await watchBuildEvents(unexpected, root);
    assert.deepEqual(imported.args, []);
    await imported.stop();
    assert.equal(await readFile(user, "utf8"), summary);
  } finally {
    await rm(root, { recursive: true, force: true });
  }
});
