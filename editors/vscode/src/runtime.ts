import { execFile } from "node:child_process";
import { constants } from "node:fs";
import { access, stat } from "node:fs/promises";
import { homedir } from "node:os";
import { delimiter, isAbsolute, join, relative, sep } from "node:path";
import { promisify } from "node:util";

const run = promisify(execFile);

export async function execute(command: string, args: string[], cwd?: string, timeout = 10000) {
    return run(command, args, { cwd, timeout, windowsHide: true, maxBuffer: 1024 * 1024 });
}

export async function executable(name: string, extra: string[] = []): Promise<string | undefined> {
    const file = process.platform === "win32" ? name + ".exe" : name;
    const dirs = [...(process.env.PATH ?? "").split(delimiter), ...extra];
    for (const dir of dirs) {
        if (!isAbsolute(dir)) continue;
        const path = join(dir, file);
        try {
            await access(path, constants.X_OK);
            if ((await stat(path)).isFile()) return path;
        } catch { /* Try the next directory. */ }
    }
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
    const { stdout } = await execute(path, ["--version"], cwd);
    const version = /^bazel (\S+-trufflestar\.\d+)\s*$/m.exec(stdout)?.[1];
    if (!version) throw Error("This executable did not report a Banda version. Choose a TruffleStar build of Bazel.");
    return version;
}

export function defaultTarget(root: string, directory: string) {
    const pkg = relative(root, directory).split(sep).join("/");
    if (isAbsolute(pkg) || pkg === ".." || pkg.startsWith("../") || /[:\s]/.test(pkg)) return "//...";
    return "//" + pkg + ":all";
}

export async function findTern() {
    const tern = await executable("tern", [join(homedir(), ".local", "bin"), "/Applications/Tern.app/Contents/MacOS"]);
    if (!tern) throw Error("Install Tern and enable its CLI to use the Bazel dashboard.");
    return tern;
}
