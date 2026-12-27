import { mkdtemp, open, readFile, rm, stat } from "node:fs/promises";
import { homedir, tmpdir } from "node:os";
import { join, resolve } from "node:path";
import { StringDecoder } from "node:string_decoder";
import { stripVTControlCharacters } from "node:util";

export type BuildEvent =
    | { type: "test"; label: string; status: string; duration?: number; message?: string }
    | { type: "diagnostic"; file: string; line: number; column: number; warning: boolean; message: string };

function diagnostic(text: string): BuildEvent | undefined {
    const line = stripVTControlCharacters(text).trim();
    // Bazel prefixes the severity. Compilers typically print it after the location.
    const location = /^(?:(ERROR|WARNING):\s+)?(.+?):(\d+)(?::(\d+))?:\s*(.+)$/.exec(line);
    if (!location) return;
    const [, prefix, file, row, col, textAfter] = location;
    if (file.includes("://")) return;
    const tool = /^(?:fatal )?(error|warning)(?: \w+)?:\s*(.+)$/i.exec(textAfter);
    if (!prefix && !tool) return;
    const number = Number(row), column = Number(col ?? 1);
    if (!(number > 0 && number < 2 ** 31 && column > 0 && column < 2 ** 31)) return;
    return {
        type: "diagnostic", file, line: number, column,
        message: tool?.[2] ?? textAfter, warning: (prefix ?? tool?.[1]).toLowerCase() === "warning"
    };
}

// Keep an incomplete JSON record and the unfinished line of each progress
// stream. Drop oversized records through their newline, then resume normally.
class Lines {
    private tail = "";
    private overflow = false;

    constructor(private limit: number, private line: (text: string) => void) {}

    push(text: string) {
        for (let start = 0; start < text.length;) {
            const end = text.indexOf("\n", start);
            const part = text.slice(start, end < 0 ? undefined : end);
            if (this.tail.length + part.length > this.limit) this.overflow = true;
            if (!this.overflow) this.tail += part;
            if (end < 0) return;
            if (!this.overflow && this.tail) this.line(this.tail);
            this.tail = "";
            this.overflow = false;
            start = end + 1;
        }
    }
}

export class BuildEvents {
    private readonly decoder = new StringDecoder("utf8");
    private readonly records = new Lines(2 ** 20, line => this.record(line));
    private readonly stderr = new Lines(16384, line => this.problem(line));
    private readonly stdout = new Lines(16384, line => this.problem(line));

    constructor(private accept: (event: BuildEvent) => void) {}

    push(bytes: Buffer) { this.records.push(this.decoder.write(bytes)); }

    finish() {
        this.records.push(this.decoder.end() + "\n");
        this.stderr.push("\n");
        this.stdout.push("\n");
    }

    private problem(line: string) {
        const event = diagnostic(line);
        if (event) this.accept(event);
    }

    private record(line: string) {
        let event;
        try { event = JSON.parse(line); } catch { return; }
        const progress = event?.progress;
        if (typeof progress?.stderr === "string") this.stderr.push(progress.stderr);
        if (typeof progress?.stdout === "string") this.stdout.push(progress.stdout);
        const label = event?.id?.testSummary?.label;
        const summary = event?.testSummary;
        if (typeof label !== "string" || typeof summary?.overallStatus !== "string") return;
        const millis = summary.totalRunDurationMillis ?? Number.parseFloat(summary.totalRunDuration) * 1000;
        const failed = summary.failed?.[0]?.uri;
        this.accept({
            type: "test", label, status: summary.overallStatus,
            duration: Number.isFinite(+millis) && +millis >= 0 ? +millis : undefined,
            message: typeof failed === "string" ? failed : undefined
        });
    }
}

// The injected client default precedes common/build/test and CLI options.
// Another "always" entry has the same precedence, so yield to it as well.
async function reserved(cwd: string) {
    const files = new Set([join(cwd, ".bazelrc"), join(homedir(), ".bazelrc"),
        process.platform === "win32" ? join(process.env.ProgramData ?? "C:\\ProgramData", "bazel.bazelrc") : "/etc/bazel.bazelrc"]);
    for (const path of process.env.BAZELRC?.split(",") ?? []) if (path) files.add(resolve(cwd, path));
    for (const file of files) {
        if (files.size > 32) return true;
        try {
            const info = await stat(file);
            if (!info.isFile() || info.size > 2 ** 20) return true;
            const rc = (await readFile(file, "utf8")).replace(/\\\r?\n/g, "");
            if (/^[ \t]*['"]?always['"]?[ \t]+.*--build_event_json_file\b/m.test(rc)) return true;
            const imports = /^[ \t]*(?:(?:try-)?import|try-import-if-bazel-version[ \t]+\S+)[ \t]+([^#\r\n]+)/gm;
            for (const match of rc.matchAll(imports)) {
                const path = match[1].trim().replace(/^["']|["']$/g, "").replace(/^%workspace%/, () => cwd);
                files.add(resolve(cwd, path));
            }
        } catch (error) {
            if ((error as NodeJS.ErrnoException).code !== "ENOENT") return true;
        }
    }
    return false;
}

export interface EventWatch {
    args: string[];
    stop(): Promise<void>;
}

export async function watchBuildEvents(accept: (event: BuildEvent) => void, cwd?: string,
    args: readonly string[] = []): Promise<EventWatch> {
    if (args.some(arg => /^--build_event_json_file(?:=|$)/.test(arg)) || cwd && await reserved(cwd)) {
        return { args: [], stop: async () => {} };
    }
    const dir = await mkdtemp(join(tmpdir(), "trufflestar-bep-"));
    const path = join(dir, "events.jsonl");
    const events = new BuildEvents(accept);
    const buffer = Buffer.allocUnsafe(65536);
    let offset = 0;
    async function read(final: boolean) {
        let file;
        try {
            file = await open(path, "r");
            const { size } = await file.stat();
            const end = final ? size : Math.min(size, offset + 2 ** 20);
            while (offset < end) {
                const { bytesRead } = await file.read(buffer, 0, Math.min(buffer.length, end - offset), offset);
                if (!bytesRead) break;
                offset += bytesRead;
                events.push(buffer.subarray(0, bytesRead));
            }
        } catch (error) {
            if ((error as NodeJS.ErrnoException).code !== "ENOENT") throw error;
        } finally {
            await file?.close();
        }
    }
    let reading: Promise<void> | undefined;
    const timer = setInterval(() => {
        reading ??= read(false).catch(() => {}).finally(() => { reading = undefined; });
    }, 150);
    timer.unref();
    let stopping: Promise<void> | undefined;
    async function finish() {
        clearInterval(timer);
        try {
            await reading;
            await read(true);
            events.finish();
        } finally {
            await rm(dir, { recursive: true, force: true, maxRetries: 3 });
        }
    }
    return {
        args: ["--default_override=0:always=--build_event_json_file=" + path],
        stop: () => stopping ??= finish()
    };
}
