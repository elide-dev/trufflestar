import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import test from "node:test";
import { build } from "esbuild";

const bundle = await build({
  entryPoints: ["src/targets.ts"], platform: "node", format: "esm", bundle: true, write: false
});
const { targets } = await import("data:text/javascript;base64," + Buffer.from(bundle.outputFiles[0].contents).toString("base64"));

test("literal targets in multiline calls include rules, macros, native rules and suites", () => {
  const text = [
    'load(":rules.bzl", "my_macro")',
    'my_macro(',
    '    srcs = glob(["**/*.md"], exclude = ["drafts/**"]),',
    '    name = # comment with ) and a fake name="no"',
    '        "intro/start-here.md",',
    '    deps = select({"//conditions:default": [":docs"]}),',
    ')',
    "native.cc_test ( name='unit+cpu', size='small' )",
    'test_suite(name="all_checks", tests = [":unit+cpu"])',
    'filegroup(name="unit_test") # the target name does not decide the action',
    'native.test_suite(name = "native_checks")',
  ].join("\r\n");
  assert.deepEqual(targets(text), [
    { name: "intro/start-here.md", rule: "my_macro", line: 1, character: 0, test: false },
    { name: "unit+cpu", rule: "native.cc_test", line: 7, character: 0, test: true },
    { name: "all_checks", rule: "test_suite", line: 8, character: 0, test: true },
    { name: "unit_test", rule: "filegroup", line: 9, character: 0, test: false },
    { name: "native_checks", rule: "native.test_suite", line: 10, character: 0, test: true },
  ]);
});

test("positions count UTF-16 units, BOM, multiple statements, triple strings and bare CR", () => {
  const lead = 'print("🌟 # not a comment"); ';
  const text = '\uFEFFfilegroup(name="one")\r' + lead + "py_test(name=r'two')\r" +
    '"""ignore\ncc_test(name="hidden")\n"""\n' + "filegroup(name='''three''')";
  assert.deepEqual(targets(text), [
    { name: "one", rule: "filegroup", line: 0, character: 1, test: false },
    { name: "two", rule: "py_test", line: 1, character: lead.length, test: true },
    { name: "three", rule: "filegroup", line: 5, character: 0, test: false },
  ]);
});

test("comments, escaped quotes, nested calls and non-rule statements are ignored", () => {
  const source = [
    '# fake(name="comment")',
    'x = "escaped \\" fake(name=\'string\')"',
    'doc = r\'\'\'ignore nested quotes " and brackets ) (',
    'test_suite(name="hidden")',
    "'''",
    'def helper(name="parameter"):',
    '    cc_test(name="body"); cc_test(name="second")',
    'def helper2(): pass; other(name="inline")',
    'other.module(name="qualified")',
    'x = assigned(name="rhs")',
    'outer(inner(name="nested"))',
    'outer(srcs=[inner(name="list")])',
    'outer(args={"n": inner(name="dict")})',
    'outer(name="conditional") if enabled else None',
    'outer(name="attribute").field',
    '[generated(name="loop") for x in xs]',
    'dict(name="dict")',
    'load(":defs.bzl", name="export")',
    'package(name="package")',
    'native.package(name="package")',
    'exports_files(name="export")',
    'native.existing_rule(name="existing")',
    'filegroup(srcs=[inner(name="nested")], name="real")',
  ];
  assert.deepEqual(targets(source.join("\n")), [
    { name: "real", rule: "filegroup", line: source.length - 1, character: 0, test: false },
  ]);
});

test("computed names, duplicate arguments, label syntax and target patterns do not become lenses", () => {
  for (const value of [
    "NAME", "'pre' + suffix", "'a' 'b'", "'%s' % name", "'abc'.format()", "'ab'[0]",
    'select({"//conditions:default": "chosen"})', '"x" if v else "y"', '("grouped")',
    '"escaped\\123"', '"//pkg:other"', '":other"', '"@dep//:x"', '"../x"', '"a/./b"',
    '"a/../b"', '"a//b"', '"a/"', '"/abs"', '""', '"..."', '"*"', '"all"', '"all-targets"'
  ]) {
    assert.deepEqual(targets("cc_library(name = " + value + ")"), [], value);
  }
  for (const source of [
    'x(name="a", name="b")', 'x(name="a", **attrs)', 'x(name == "a")',
    'x(name="a", bad=)', 'x(name="a",,)', 'x(name="a", deps=[1,2})',
    'x(name="a", srcs=[] deps=[])', 'x(attrs={}; name="a")',
    'x(name="a"', 'x(name="a") + more()', 'x(name="a", desc="unclosed)',
  ]) assert.deepEqual(targets(source), [], source);
});

test("explicit continuations and comparisons in other attributes preserve the call", () => {
  const text = "filegroup \\\n   (name='selected', tags=['ok'] if MODE == 'opt' else [])";
  assert.deepEqual(targets(text), [
    { name: "selected", rule: "filegroup", line: 0, character: 0, test: false },
  ]);
});

test("completed calls survive an incomplete edit and a large nested argument", () => {
  const nested = 'inner(name="ignored"),'.repeat(5000);
  assert.deepEqual(targets('filegroup(srcs=[' + nested + '], name="one")\nx(name="editing"'), [
    { name: "one", rule: "filegroup", line: 0, character: 0, test: false },
  ]);
});

test("catalog and package use the same rule names as their BUILD files", async () => {
  for (const [pkg, names] of [["catalog", ["manual", "index"]], ["package", ["chapters", "book"]]]) {
    const source = await readFile(new URL("../../../examples/" + pkg + "/BUILD.bazel", import.meta.url), "utf8");
    assert.deepEqual(targets(source).map(t => t.name), names);
  }
});
