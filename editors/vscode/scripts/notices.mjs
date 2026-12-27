// Run after elide install --ecosystems npm --frozen and bazel build --config=local //:trufflestar_dap.
// Bazel verifies the archive and JAR pins. Elide verifies package-lock.json.
import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { createRequire } from "node:module";
import { existsSync, mkdirSync, readFileSync, readdirSync, realpathSync, writeFileSync } from "node:fs";
import { basename, join, sep } from "node:path";
import { fileURLToPath } from "node:url";

const extension = fileURLToPath(new URL("../", import.meta.url));
const root = join(extension, "../..");
const read = file => readFileSync(file, "utf8").replaceAll("\r\n", "\n");
const json = file => JSON.parse(read(file));
const sections = ["TruffleStar editor tooling — third-party notices"];
function section(title, ...lines) {
  sections.push([title, "=".repeat(title.length), "", ...lines].join("\n").trimEnd());
}

// Keep these versions tied to the deploy JAR. A new external dependency
// requires a notice review, even when it arrives transitively.
const version = "25.7.0-elide.17";
const graal = "https://github.com/elide-dev/graal/blob/b4ee476548b8d06924d8df1b076aad7cf531bdbd";
const upl = [
  "polyglot:polyglot", "regex:regex", "sdk:collections", "sdk:nativeimage", "sdk:word",
  "shadowed:xz", "truffle:truffle-api", "truffle:truffle-compiler",
  "truffle:truffle-runtime"
].map(name => "org.graalvm." + name);
const { artifacts } = json(join(root, "maven_install.json"));
const expected = new Set(["gson-2.15.0.jar"]);
for (const id of [...upl, "org.graalvm.shadowed:icu4j"]) {
  assert.equal(artifacts[id].version, version, `Review the licenses for ${id}`);
  expected.add(`${id.split(":")[1]}-${version}.jar`);
}
// Read logical names only, including Bazel's space-prefixed escaped records.
// The remote JDK in the runfiles is supplied by the user in the extension.
const manifest = read(join(root, "bazel-bin/trufflestar_dap.runfiles_manifest"));
const jars = new Set();
for (const line of manifest.split("\n")) {
  const name = line.trimStart().split(" ", 1)[0];
  if (!name.endsWith(".jar") || name.startsWith("_main/") ||
      name.startsWith("rules_java++toolchains+remotejdk")) continue;
  jars.add(basename(name).replace(/^processed_/, ""));
}
assert.deepEqual(jars, expected, "Review third-party notices for the changed editor runtime");

// The Maven JARs omit these texts. The SDK, regex and Truffle projects have
// identical LICENSE.md files. The original ICU and XZ versions are pinned in
// truffle/mx.truffle/suite.py at the Graal revision above.
function vendored(name, sha256) {
  const text = read(join(extension, "notices", name));
  assert.equal(createHash("sha256").update(text).digest("hex"), sha256, name);
  return text;
}
section(`GraalVM libraries ${version}`, ...upl,
  `\n${graal}/truffle/LICENSE.md`,
  vendored("graal-upl.txt", "4a9972e09a394d6a9f693d3e8343d4918e5c0c25863665320a7fd3b6dcac4571"));
section(`ICU4J and ICU4J Charset 78.2 (org.graalvm.shadowed:icu4j:${version})`,
  "https://github.com/unicode-org/icu/blob/release-78.2/LICENSE",
  vendored("icu4j.txt", "e55522d81edc687a341a4411e0776e54ca654e90147f354a90458aaced4116af"));
section("XZ for Java 1.12 (org.graalvm.shadowed:xz)",
  "https://github.com/tukaani-project/xz-java/blob/v1.12/COPYING",
  vendored("xz-java.txt", "1e77ef26cee5216d6531e49cbf2f6111a0270dc7b322fc65477063c5aff88766"));

// Use the source archive Bazel fetched to build libpegparser.jar. Only the
// parser ships. Tokenizer.java carries a separate PSF license.
const parser = "23ef5824c8fed29d91145a3caf0f7aa77905685d";
assert(read(join(root, "MODULE.bazel")).includes("graalpython-" + parser),
  "Review the GraalPy parser notices for the new revision");
const source = join(realpathSync(join(root, "bazel-out")), "../../../external/+mx_suite+graalpython");
const upstream = read(join(source, "THIRD_PARTY_LICENSE.txt"));
const python = upstream.indexOf("\nPython 3.10.5\n");
const start = upstream.indexOf("\nPYTHON SOFTWARE FOUNDATION LICENSE VERSION 2\n", python);
const end = upstream.indexOf("\nBEOPEN.COM LICENSE AGREEMENT", start);
assert(python >= 0 && start > python && end > start, "Missing GraalPy tokenizer license");
section("GraalPy PEG parser", `https://github.com/elide-dev/graalpython/tree/${parser}`,
  "TruffleStar renames the generated parser to StarParser and allows assert as an identifier.\n",
  read(join(source, "LICENSE.txt")));
section("GraalPy Tokenizer.java", "Copyright (c) 2021, 2026, Oracle and/or its affiliates.",
  "Copyright (C) 1996-2021 Python Software Foundation",
  "GraalPy adapts the CPython tokenizer to Java. TruffleStar includes it unchanged.",
  upstream.slice(start, end));
section("Gson 2.15.0", "https://github.com/google/gson/tree/gson-parent-2.15.0",
  "Copyright 2008 Google Inc.", read(join(root, "LICENSE-APACHE")));

section("Bazel Starlark debugger protocol",
  "https://github.com/bazelbuild/bazel/blob/ae695b6c4615882b8eb53c87ee9f324028f11776/src/main/java/com/google/devtools/build/lib/starlarkdebug/proto/starlark_debugging.proto",
  "Copyright 2017 The Bazel Authors. All rights reserved.",
  "TypeScript bindings generated with protoc-gen-es 2.17.0.", read(join(root, "LICENSE-APACHE")));

// Elide links each package to its own dependencies. Follow Node's lookup
// order from the actual importer, then check every production lock entry.
const installed = new Map();
function collect(dir) {
  const manifest = join(dir, "package.json");
  const lookup = createRequire(manifest);
  for (const name of Object.keys(json(manifest).dependencies ?? {})) {
    const parent = lookup.resolve.paths(name)?.find(path =>
      (path === join(dir, "node_modules") || dir.startsWith(path + sep)) &&
      existsSync(join(path, name, "package.json")));
    assert(parent, `Missing dependency ${name} from ${dir}`);
    const child = realpathSync(join(parent, name));
    const pkg = json(join(child, "package.json"));
    assert.equal(pkg.name, name);
    const key = name + "@" + pkg.version;
    if (installed.has(key)) continue;
    installed.set(key, child);
    collect(child);
  }
}
collect(extension);
const { packages } = json(join(extension, "package-lock.json"));
const production = new Set();
for (const [path, pin] of Object.entries(packages)) {
  if (!path || pin.dev) continue;
  const key = path.split("node_modules/").at(-1) + "@" + pin.version;
  const dir = installed.get(key);
  assert(dir, `Run elide install --ecosystems npm --frozen to restore ${key}`);
  if (production.has(key)) continue;
  production.add(key);
  const pkg = json(join(dir, "package.json"));
  // The npm tarball carries its licenses in the individual source files.
  if (pkg.name === "@bufbuild/protobuf") {
    assert.equal(pkg.version, "2.17.0", "Review Buf and varint license notices");
    const header = read(join(dir, "dist/cjs/wire/varint.js")).match(/^.*?\n((?:\/\/.*\n)+)/)?.[1];
    assert(header?.includes("OF THIS SOFTWARE") && header.includes("Copyright 2008 Google Inc."));
    section(pkg.name + " " + pkg.version, "Copyright 2021-2026 Buf Technologies, Inc.",
      read(join(root, "LICENSE-APACHE")), header.replace(/^\/\/ ?/gm, ""));
    continue;
  }
  const files = readdirSync(dir).sort().filter(name =>
    /^(license|copying|notice|thirdpartynotices)(\..+)?$/i.test(name));
  assert(files.some(name => /^(license|copying)/i.test(name)), `No license for ${path}`);
  section(`${pkg.name} ${pkg.version} (${pin.license})`, ...files.map(file => read(join(dir, file))));
}

assert.deepEqual(new Set(installed.keys()), production, "Unexpected production dependency");
mkdirSync(join(extension, "out"), { recursive: true });
writeFileSync(join(extension, "out/ThirdPartyNotices.txt"), sections.join("\n\n") + "\n");
