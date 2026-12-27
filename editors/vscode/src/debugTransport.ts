import { create, type MessageInitShape } from "@bufbuild/protobuf";
import { sizeDelimitedDecodeStream, sizeDelimitedEncode } from "@bufbuild/protobuf/wire";
import { createConnection, createServer, type Socket } from "node:net";
import { setTimeout as delay } from "node:timers/promises";
import { DebugEventSchema, DebugRequestSchema, type DebugEvent } from "./starlark_debugging_pb";

const host = "127.0.0.1";
type Payload = NonNullable<MessageInitShape<typeof DebugRequestSchema>["payload"]>;
type Pending = { resolve: (value: DebugEvent["payload"]) => void; reject: (err: Error) => void };

// Bazel needs the port before launch and does not report the port it obtains for zero.
export function availablePort(): Promise<number> {
    return new Promise((resolve, reject) => {
        const socket = createServer();
        socket.once("error", reject);
        socket.listen(0, host, () => {
            const address = socket.address();
            socket.close(() => {
                if (!address || typeof address === "string") reject(Error("Unable to select a debug port."));
                else resolve(address.port);
            });
        });
    });
}

async function connect(port: number, signal: AbortSignal) {
    const end = Date.now() + 30000;
    while (Date.now() < end) {
        signal.throwIfAborted();
        const socket = createConnection({ port, host, signal });
        try {
            await new Promise<void>((resolve, reject) => {
                socket.once("error", reject);
                socket.once("connect", resolve);
            });
            return socket;
        } catch (error) {
            socket.destroy();
            if ((error as NodeJS.ErrnoException).code !== "ECONNREFUSED") throw error;
            await delay(100, undefined, { signal });
        }
    }
    throw Error("Banda debugger did not start in 30 seconds. Check the Debug Console and other running builds.");
}

// Starlark debug protocol from Bazel 9.4.0. The reader handles split and
// coalesced TCP frames. Unsolicited events have sequence number zero.
export class DebugTransport {
    private sequence = 0n;
    private readonly pending = new Map<bigint, Pending>();
    private socket?: Socket;

    async open(port: number, signal: AbortSignal, event: (payload: DebugEvent["payload"]) => void) {
        const socket = this.socket = await connect(port, signal);
        void this.read(socket, event).catch(error => this.close(error));
    }

    private async read(socket: Socket, event: (payload: DebugEvent["payload"]) => void) {
        for await (const { sequenceNumber, payload } of sizeDelimitedDecodeStream(DebugEventSchema, socket)) {
            if (!sequenceNumber) {
                event(payload);
                continue;
            }
            const waiter = this.pending.get(sequenceNumber);
            this.pending.delete(sequenceNumber);
            if (payload.case === "error") waiter?.reject(Error(payload.value.message));
            else waiter?.resolve(payload);
        }
        this.close();
    }

    async send(payload: Payload) {
        const socket = this.socket;
        if (!socket || socket.destroyed) throw Error("Banda debugger disconnected.");
        const sequenceNumber = ++this.sequence;
        const bytes = sizeDelimitedEncode(DebugRequestSchema, create(DebugRequestSchema, { sequenceNumber, payload }));
        const timeout = setTimeout(() => {
            this.pending.get(sequenceNumber)?.reject(Error("Banda timed out handling " + payload.case));
            this.pending.delete(sequenceNumber);
        }, 15000);
        try {
            return await new Promise<DebugEvent["payload"]>((resolve, reject) => {
                this.pending.set(sequenceNumber, { resolve, reject });
                socket.write(bytes);
            });
        } finally {
            clearTimeout(timeout);
            this.pending.delete(sequenceNumber);
        }
    }

    close(error = Error("Banda debugger disconnected.")) {
        this.socket?.destroy();
        for (const pending of this.pending.values()) pending.reject(error);
        this.pending.clear();
    }
}
