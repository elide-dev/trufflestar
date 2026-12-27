package dev.trufflestar;

import static org.junit.Assert.*;

import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.Source;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public final class TypeSyntaxTest {
  @Rule public final TemporaryFolder temp = new TemporaryFolder();

  private static Source source(String file, String text) {
    return Source.newBuilder("starlark", text, file).buildLiteral();
  }

  private static PolyglotException reject(Context context, Source source) {
    var ex = assertThrows(PolyglotException.class, () -> context.eval(source));
    assertTrue(source.getCharacters() + ": " + ex, ex.isSyntaxError());
    assertNotNull(ex.getSourceLocation());
    return ex;
  }

  @Test
  public void optInPartitionsTheSharedParseCacheAndOnlyAppliesToExtensions() {
    var module = source("defs.bzl", "def f(a: str) -> str: return a");
    try (var engine =
            Engine.newBuilder("starlark").option("engine.WarnInterpreterOnly", "false").build();
        var typed =
            Context.newBuilder("starlark")
                .engine(engine)
                .option("starlark.TypeSyntax", "true")
                .build();
        var plain = Context.newBuilder("starlark").engine(engine).build()) {
      typed.eval(module);
      reject(plain, module);
      reject(plain, source("return.bzl", "def f() -> str: return 's'"));
      reject(plain, source("values.bzl", "value: str = 'a'"));
      reject(plain, source("alias.bzl", "type X = str"));
      reject(typed, source("BUILD.bazel", "a: str = 'x'"));
      reject(typed, source("script.star", "def f(a: str): return a"));
      plain.eval(source("ordinary.bzl", "def cast(a, b): return b\nx = cast(None, 1)"));
    }
  }

  @Test
  public void annotationsDoNotExecuteResolveNamesOrChangeArgumentBinding() {
    try (var context = StarlarkEngine.standalone(true).build()) {
      context.eval(
          source(
              "defs.bzl",
              """
              type Result[T] = dict[str, T] | None
              PREFIX: Result[Missing] = "ok"
              def emit[T, U](a: T, b: U = "default", *args: tuple[str, ...],
                             suffix: str = "!", **kw: dict[str, str]) -> fail("return type"):
                  out: list[T]
                  out = [PREFIX, a, b] + list(args)
                  result: str = cast(fail("cast type"), suffix + kw["key"])
                  return out + [result]
              def identity(x: never_called()) -> Unresolved: return x
              """));
      var result =
          context.eval(
              source(
                  "BUILD",
                  """
                  load(":defs.bzl", "emit", "identity")
                  filegroup(name=identity("first"), srcs=emit("A", key="one"))
                  filegroup(name="second", srcs=emit("A", "B", "C", suffix="-", key="two"))
                  """));
      assertEquals("first", result.getArrayElement(0).getMember("name").asString());
      assertEquals(
          List.of("ok", "A", "default", "!one"),
          result.getArrayElement(0).getMember("srcs").as(List.class));
      assertEquals(
          List.of("ok", "A", "B", "C", "-two"),
          result.getArrayElement(1).getMember("srcs").as(List.class));
    }
  }

  @Test
  public void packageModePropagatesTheOptionThroughLoadsWithoutLeakingToLaterCalls()
      throws Exception {
    var root = temp.getRoot().toPath();
    Files.writeString(
        root.resolve("BUILD.bazel"),
        "load(':defs.bzl', 'name')\nfilegroup(name=name('hello'), srcs=[])\n");
    Files.writeString(
        root.resolve("defs.bzl"),
        "load(':helper.bzl', 'identity')\ndef name(s): return identity(s)\n");
    Files.writeString(root.resolve("helper.bzl"), "def identity(s: str) -> str: return s\n");
    assertEquals(Map.of("hello", List.of()), PackageHost.evaluate(root, "", true));
    var error =
        assertThrows(
            StarlarkEngine.EvaluationException.class, () -> PackageHost.evaluate(root, ""));
    assertTrue(error.isSyntaxError());
    assertEquals("//:helper.bzl", error.location().file());
  }

  @Test
  public void syntaxOnlyStillRejectsMalformedAndUnsupportedConstructs() {
    try (var context = StarlarkEngine.standalone(true).build()) {
      for (var invalid :
          List.of(
              "def f(x:): pass",
              "def f() ->: pass",
              "def f(x: int, x: str): pass",
              "def f(x: int, /): pass",
              "def f(x: int = undefined): pass",
              "def f(x: int): return undefined",
              "def f(x: int): return isinstance(x, int)",
              "def f(x): type Y = int",
              "def f[T, T](): pass",
              "def f[T: int](): pass",
              "def f[*T](): pass",
              "def f(a: (n := ...)): pass",
              "def f(a: list[str,]): pass",
              "def f() -> str ** str: pass",
              "a: {1} = 'x'",
              "type A = {x for x in xs}",
              "x = cast(list[int ** str], 1)",
              "def cast(a, b): pass",
              "def f(x):\n    x: int = 1",
              "def f(x):\n    y = x\n    y: str = x",
              "x[0]: str = 'v'",
              "type X = int\nx = X",
              "type Foo[T, T] = T",
              "x = cast(int)",
              "x = cast(int, 1, 2)",
              "x = cast(type=int, value=1)",
              "x = cast(Any, unknown)",
              "x = ...")) {
        reject(context, source("invalid.bzl", invalid));
      }
      var ex =
          reject(context, source("location.bzl", "def f(x: int) -> str:\n    return missing\n"));
      assertEquals(2, ex.getSourceLocation().getStartLine());
      assertEquals(12, ex.getSourceLocation().getStartColumn());
    }
  }

  @Test
  public void uninitializedDeclarationsHaveNoRuntimeExport() {
    try (var context = StarlarkEngine.standalone(true).build()) {
      context.eval(source("decl.bzl", "UNSET: int"));
      var ex =
          assertThrows(
              PolyglotException.class,
              () -> context.eval(source("BUILD", "load(':decl.bzl', 'UNSET')")));
      assertFalse(ex.isSyntaxError());
      assertTrue(ex.getMessage(), ex.getMessage().contains("does not export UNSET"));
    }
  }
}
