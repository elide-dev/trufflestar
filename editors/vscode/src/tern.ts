import { createHash } from "node:crypto";
import { access, mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { isAbsolute, join } from "node:path";
import { execute, executable } from "./runtime";

export const version = "0.5.0";
export const release = "https://github.com/sgammon/bazel-tern/releases/download/v" + version + "/bazel-tern-plugin.tar.gz";
const sha256 = "04a4e3f931e83c57c3253572c67844c6b7b386784e338620d2f489837f97b9d8";

export function inTern(env: NodeJS.ProcessEnv) {
    return env.TERN_TSP !== "0" && Boolean(env.TERN_PANE || env.TERN_BAZEL_ROOT || env.TERM_PROGRAM?.toLowerCase() === "tern");
}

interface Plugin { id: string; version: string; status: string }
export async function installed(tern: string): Promise<Plugin | undefined> {
    const { stdout } = await execute(tern, ["plugin", "list", "--json"]);
    const list: { plugins: Plugin[] } = JSON.parse(stdout);
    return list.plugins.find(plugin => plugin.id === "bazel");
}

export async function unpack(bytes: Uint8Array, dir: string) {
    if (createHash("sha256").update(bytes).digest("hex") !== sha256) {
        throw Error("Unexpected bazel-tern archive checksum. Installation cancelled.");
    }
    const archive = join(dir, "bazel.tar.gz");
    await writeFile(archive, bytes, { flag: "wx" });
    await execute("/usr/bin/tar", ["-xzf", archive, "-C", dir, "--exclude=._*", "bazel"]);
    const folder = join(dir, "bazel");
    await Promise.all(["dispatch.mjs", "plugin.toml", "zsh/.zshrc"].map(f => access(join(folder, f))));
    return folder;
}

export async function install(tern: string) {
    if (await installed(tern)) return;
    const response = await fetch(release, { signal: AbortSignal.timeout(30000) });
    if (!response.ok) throw Error("Could not download bazel-tern (HTTP " + response.status + ").");
    const dir = await mkdtemp(join(tmpdir(), "trufflestar-tern-"));
    try {
        const folder = await unpack(new Uint8Array(await response.arrayBuffer()), dir);
        await execute(tern, ["plugin", "install", folder, "--json"], undefined, 30000);
    } finally {
        await rm(dir, { recursive: true, force: true });
    }
}

export async function nodeForTern() {
    const node = await executable("node");
    if (node && Number((await execute(node, ["-p", "process.versions.node.split('.')[0]"])).stdout) >= 22) return node;
    throw Error("The Bazel plugin for Tern requires Node.js 22+ on PATH.");
}

export async function dispatcher(tern: string) {
    const { stdout } = await execute(tern, ["plugin", "dir", "--json"]);
    const dir = JSON.parse(stdout).dir;
    if (!isAbsolute(dir)) throw Error("Tern did not report a plugin directory.");
    let root = join(dir, "bazel");
    try {
        root = (await readFile(root + ".path", "utf8")).trim();
        if (!isAbsolute(root)) throw Error("Expected an absolute path for the linked Tern plugin.");
    } catch (error) {
        if ((error as NodeJS.ErrnoException).code !== "ENOENT") throw error;
    }
    const script = join(root, "dispatch.mjs");
    await access(script);
    return script;
}
