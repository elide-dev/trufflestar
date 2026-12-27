import { execFile } from "node:child_process";
import { constants } from "node:fs";
import { access, realpath, stat } from "node:fs/promises";
import { homedir } from "node:os";
import { delimiter, isAbsolute, join, relative, sep } from "node:path";
import { promisify } from "node:util";

const run = promisify(execFile);

export async function execute(command: string, args: string[], cwd?: string, timeout = 10000) {
    return run(command, args, { cwd, timeout, windowsHide: true, maxBuffer: 1024 * 1024 });
}

export async function executable(name: string, extra: string[] = [], excluded: string[] = []): Promise<string | undefined> {
    const file = process.platform === "win32" && !/\.exe$/i.test(name) ? name + ".exe" : name;
    const dirs = [...(process.env.PATH ?? "").split(delimiter), ...extra];
    for (const dir of dirs) {
        if (!isAbsolute(dir)) continue;
        const path = join(dir, file);
        try {
            await access(path, constants.X_OK);
            if ((await stat(path)).isFile() && await outsideWorkspace(path, excluded)) return path;
        } catch { /* Try the next directory. */ }
    }
}

async function outsideWorkspace(path: string, roots: string[]) {
    if (!roots.length) return true;
    const actual = await realpath(path);
    return roots.every(root => [path, actual].every(candidate => {
        const part = relative(root, candidate);
        return isAbsolute(part) || part === ".." || part.startsWith(".." + sep);
    }));
}

// Discovery is filesystem-only. Never invoke a shim when VS Code enumerates MCP servers.
export async function bandaCandidates(bazel: string, workspaces: string[]): Promise<string[]> {
    const roots = [...workspaces];
    for (const root of workspaces) {
        try { roots.push(await realpath(root)); } catch { /* Keep the logical workspace path. */ }
    }
    const candidates = new Set<string>();
    for (const name of new Set([bazel, "bazel", "banda"])) {
        if (isAbsolute(name)) {
            try {
                if ((await stat(name)).isFile() && await outsideWorkspace(name, roots)) candidates.add(name);
            } catch { /* The configured Bazel may no longer be installed. */ }
        } else if (/^[a-zA-Z0-9_][a-zA-Z0-9_.-]*$/.test(name)) {
            const path = await executable(name, [], roots);
            if (path) candidates.add(path);
        }
    }
    return [...candidates];
}

export function javaVersion(output: string): number {
    return Number(/version "(\d+)/i.exec(output)?.[1] ?? 0);
}

export async function findJava(home: string): Promise<string> {
    const bin = (dir: string) => join(dir, "bin", process.platform === "win32" ? "java.exe" : "java");
    if (home && !isAbsolute(home)) throw Error("trufflestar.javaHome must be an absolute Java home.");
    const candidates = home ? [bin(home)] : [
        process.env.JAVA_HOME && bin(process.env.JAVA_HOME),
        await executable("java")
    ];
    if (!home && process.platform === "darwin") {
        try {
            const { stdout } = await execute("/usr/libexec/java_home", ["-v", "25+"]);
            candidates.push(bin(stdout.trim()));
        } catch { /* No macOS JDK registry. */ }
    }
    for (const command of new Set(candidates)) {
        if (!command || !isAbsolute(command)) continue;
        try {
            const { stderr, stdout } = await execute(command, ["-version"]);
            if (javaVersion(stderr + stdout) >= 25) return command;
        } catch { /* A shim or old environment may not have a working JDK. */ }
    }
    throw Error("TruffleStar requires Java 25 or newer. Install a JDK or set trufflestar.javaHome.");
}

export function serverArgs(jar: string, service: "lsp" | "dap") {
    return [
        "--enable-native-access=ALL-UNNAMED", "--sun-misc-unsafe-memory-access=allow", "-cp", jar,
        ...(service === "dap" ? ["dev.trufflestar.DebugAdapter"] : ["dev.trufflestar.LanguageServer"])
    ];
}

export async function verifyBanda(path: string, cwd: string) {
    if (!isAbsolute(path)) throw Error("Choose an absolute path to Banda.");
    const { stdout } = await execute(path, ["--version"], cwd, 30000);
    const version = /^bazel (\d+\.\d+\.\d+(?:rc\d+)?-trufflestar\.\d+)$/.exec(stdout.trim())?.[1];
    if (!version) throw Error("This executable did not report a Banda version. Choose a TruffleStar build of Bazel.");
    return version;
}

export function packagePrefix(root: string, directory: string) {
    const pkg = relative(root, directory).split(sep).join("/");
    if (isAbsolute(pkg) || pkg === ".." || pkg.startsWith("../") || /[:\s]/.test(pkg) || pkg.includes("...")) return;
    return "//" + pkg + ":";
}

export function defaultTarget(root: string, directory: string) {
    const prefix = packagePrefix(root, directory);
    return prefix ? prefix + "all" : "//...";
}

export async function findTern() {
    const tern = await executable("tern", [join(homedir(), ".local", "bin"), "/Applications/Tern.app/Contents/MacOS"]);
    if (!tern) throw Error("Install Tern and enable its CLI to use the Bazel dashboard.");
    return tern;
}
