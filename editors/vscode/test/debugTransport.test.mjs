import assert from "node:assert/strict";
import { once } from "node:events";
import { createServer } from "node:net";
import { test } from "node:test";
import { create } from "@bufbuild/protobuf";
import { sizeDelimitedDecodeStream, sizeDelimitedEncode } from "@bufbuild/protobuf/wire";
import { build } from "esbuild";

const bundle = await build({
  stdin: {
    contents: `
      export { DebugTransport, availablePort } from "./src/debugTransport";
      export { DebugRequestSchema, DebugEventSchema } from "./src/starlark_debugging_pb";
    `,
    resolveDir: process.cwd()
  },
  platform: "node", format: "esm", bundle: true, write: false
});
const { DebugTransport, availablePort, DebugRequestSchema, DebugEventSchema } =
  await import("data:text/javascript;base64," + Buffer.from(bundle.outputFiles[0].contents).toString("base64"));

const options = { timeout: 5000 };
const start = { case: "startDebugging", value: {} };

function frame(sequenceNumber, kind, value = {}) {
  const event = create(DebugEventSchema, { sequenceNumber, payload: { case: kind, value } });
  return sizeDelimitedEncode(DebugEventSchema, event);
}

async function connection(t) {
  const listener = createServer();
  const client = new DebugTransport();
  const controller = new AbortController();
  const events = [];
  let peer;
  t.after(() => {
    client.close();
    controller.abort();
    peer?.destroy();
    listener.close();
  });
  listener.listen(0, "127.0.0.1");
  await once(listener, "listening");
  const accepted = once(listener, "connection");
  await client.open(listener.address().port, controller.signal, event => events.push(event));
  [peer] = await accepted;
  const requests = sizeDelimitedDecodeStream(DebugRequestSchema, peer);
  return { client, peer, events, controller, read: async () => (await requests.next()).value };
}

test("fragmented varint and payload, then multiple notifications and a response in one write", options, async t => {
  const { client, peer, events, read } = await connection(t);
  const started = client.send(start);
  const request = await read();
  assert.equal(request.payload.case, "startDebugging");
  const thread = { id: 42n, name: "loading 🌟".repeat(32) };
  const paused = frame(0n, "threadPaused", { thread });
  assert.ok(paused[0] & 0x80, "the length prefix spans multiple bytes");
  // Wait for each fragment to reach the receiving socket before sending the
  // next. Separate writes alone can still arrive as one TCP read.
  for (const chunk of [paused.subarray(0, 1), paused.subarray(1, 19)]) {
    const received = once(client.socket, "data");
    peer.write(chunk);
    await received;
    assert.equal(events.length, 0);
  }
  peer.write(Buffer.concat([
    paused.subarray(19),
    frame(0n, "threadContinued", { threadId: thread.id }),
    frame(0n, "error", { message: "notification" }),
    frame(request.sequenceNumber, "startDebugging")
  ]));
  assert.equal((await started).case, "startDebugging");
  assert.deepEqual(events.map(e => e.case), ["threadPaused", "threadContinued", "error"]);
  assert.equal(events[0].value.thread.name, thread.name);
  assert.equal(events[1].value.threadId, thread.id);
  assert.equal(events[2].value.message, "notification");
});

test("out-of-order success and error replies go only to their matching requests", options, async t => {
  const { client, peer, events, read } = await connection(t);
  const send = threadId => client.send({ case: "listFrames", value: { threadId } });
  const replies = Promise.allSettled([send(2n), send(3n), send(4n)]);
  const requests = [await read(), await read(), await read()];
  assert.deepEqual(requests.map(r => r.payload.value.threadId), [2n, 3n, 4n]);
  const ids = requests.map(r => r.sequenceNumber);
  assert.equal(new Set(ids).size, 3);
  assert.ok(ids.every(id => id > 0n));
  peer.write(Buffer.concat([
    frame(ids[2], "listFrames", { frame: [{ functionName: "third" }] }),
    frame(ids[2], "error", { message: "late duplicate" }),
    frame(ids[1], "error", { message: "thread resumed" }),
    frame(ids[0], "listFrames", { frame: [{ functionName: "first" }] })
  ]));
  const [first, second, third] = await replies;
  assert.equal(first.value.value.frame[0].functionName, "first");
  assert.equal(second.status, "rejected");
  assert.equal(second.reason.message, "thread resumed");
  assert.equal(third.value.value.frame[0].functionName, "third");
  assert.deepEqual(events, []);
});

for (const [reason, stop] of [
  ["peer disconnect", ({ peer }) => peer.end()],
  ["local close", ({ client }) => client.close()],
  ["abort", ({ controller }) => controller.abort()]
]) {
  test(reason + " rejects every pending request and subsequent sends", options, async t => {
    const pair = await connection(t);
    const pending = Promise.allSettled([pair.client.send(start), pair.client.send(start)]);
    await pair.read();
    await pair.read();
    stop(pair);
    for (const reply of await pending) {
      assert.equal(reply.status, "rejected");
      assert.match(reply.reason.message, /disconnect|abort/i);
    }
    await assert.rejects(pair.client.send(start), /disconnect/i);
  });
}

test("startup can be cancelled before a debugger connects", options, async () => {
  const port = await availablePort();
  const client = new DebugTransport();
  const controller = new AbortController();
  const opening = client.open(port, controller.signal, () => assert.fail("unexpected event"));
  controller.abort();
  await assert.rejects(opening, { name: "AbortError" });
});
