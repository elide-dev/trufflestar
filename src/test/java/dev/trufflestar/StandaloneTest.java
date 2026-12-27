package dev.trufflestar;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.Source;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public final class StandaloneTest {
  @Rule public TemporaryFolder workspace = new TemporaryFolder();

  private static String run(String text) {
    var output = new ByteArrayOutputStream();
    try (var context =
        Context.newBuilder("starlark")
            .option("engine.WarnInterpreterOnly", "false")
            .out(output)
            .build()) {
      context.eval(Source.newBuilder("starlark", text, "test.star").buildLiteral());
    }
    return output.toString(StandardCharsets.UTF_8);
  }

  private static void failure(String code, String expected) {
    var error = assertThrows(PolyglotException.class, () -> run(code));
    assertTrue(error.toString(), error.isGuestException());
    assertNotNull(error.getSourceLocation());
    assertTrue(error.toString(), error.getMessage().contains(expected));
  }

  @Test
  public void printWritesToContextWithGuestFormatting() {
    assertEquals(
        "🌟|[\"x\"]|False\nNone 5\n<function square>\n\n",
        run(
            """
            emit = print
            def square(x):
                return x * x
            value = emit("🌟", ["x"], False, sep="|")
            print(value, 5)
            print(square)
            print()
            """));
    failure("print('x', sep=None)", "expected string");
    failure("print('x', end='!')", "only sep");
  }

  @Test
  public void fieldsKeepAliasesAndCompareByValue() {
    assertEquals(
        """
        struct struct(a = "name", z = [1]) ["a", "z"] True
        name False missing True
        True found
        struct(items = [...])
        """,
        run(
            """
            xs = []
            s = struct(z=xs, a="name")
            getattr(s, "z").append(1)
            print(type(s), s, dir(s), s == struct(a="name", z=[1]))
            print(s.a, hasattr(s, "b"), getattr(s, "b", "missing"), xs == [1])
            d = {struct(a=(1,)): "found"}
            print(struct(a=1) == struct(a=1.0), d[struct(a=(1.0,))])
            ys = []
            cycle = struct(items=ys)
            ys.append(cycle)
            print(repr(cycle))
            """));
    failure("struct(1)", "expects 0 arguments");
    failure("struct(a=42).b", "no field");
    failure("x = {struct(items=[]): 1}", "unhashable type: 'struct'");
  }

  @Test
  public void depsetTraversesSharedBranchesAndReturnsFreshLists() {
    assertEquals(
        """
        ["D", "B", "C", "A"]
        ["D", "B", "C", "A"]
        ["A", "B", "D", "C"]
        ["A", "B", "C", "D"]
        ["B", "A"] True
        depset depset(["B", "D"], order = "preorder") True False ["to_list"]
        """,
        run(
            """
            def graph(order):
                d = depset(["D", "D"], order)
                b = depset(["B"], order, transitive=[d])
                c = depset(["C"], order, transitive=[d])
                a = depset(order=order, transitive=[b, c], direct=["A"])
                flatten = a.to_list
                flatten().append("unshared")
                print(flatten())
            graph("default")
            graph("postorder")
            graph("preorder")
            graph("topological")
            a = depset(["A"])
            b = depset(["B"])
            print(depset(order="topological", transitive=[a, b, a]).to_list(),
                  depset(["A"], transitive=[a]) == a)
            s = depset(("B",), "preorder", transitive=[depset(["D"])])
            print(type(s), s, bool(s), bool(depset()), dir(s))
            """));
    failure("depset(['a', 1])", "type 'int'");
    failure("depset([[]])", "unhashable");
    failure("depset('a')", "sequence");
    failure("depset(transitive=[1])", "must be depsets");
    failure("depset(order='unknown')", "invalid depset order");
    failure("depset(order='postorder', transitive=[depset([1], 'preorder')])", "incompatible");
    failure("depset([1]).to_list(0)", "expects 0 arguments");
    failure("list(depset([1]))", "not iterable");
  }

  @Test
  public void deepSharedDepsetsKeepTheConstructedSnapshot() {
    assertEquals(
        "1501 0 1500\n",
        run(
            """
            def deep():
                items = [0]
                current = depset(items)
                items.append(-1)
                for i in range(1, 1501):
                    current = depset([i], transitive=[current, current])
                flattened = current.to_list()
                print(len(flattened), flattened[0], flattened[-1])
            deep()
            """));
  }

  @Test
  public void moduleFieldsFreezeAndPackageUsesRealGuestValues() throws Exception {
    var root = workspace.getRoot().toPath();
    Files.writeString(
        root.resolve("defs.bzl"), "data = struct(files=depset(['a', 'a', 'b']), mutable=[])\n");
    var build = root.resolve("BUILD");
    Files.writeString(
        build, "load(':defs.bzl', 'data')\nfilegroup(name='out', srcs=data.files.to_list())");
    assertEquals(Map.of("out", List.of("a", "b")), PackageHost.evaluate(root, ""));
    Files.writeString(build, "load(':defs.bzl', 'data')\ndata.mutable.append('no')");
    var error =
        assertThrows(
            StarlarkEngine.EvaluationException.class, () -> PackageHost.evaluate(root, ""));
    assertTrue(error.toString(), error.getMessage().contains("frozen"));
  }

  @Test
  public void embeddingHostOwnsTheNames() throws Exception {
    var names = Set.of("print", "struct", "depset");
    var calls = new ArrayList<String>();
    var host =
        new StarlarkEngine.Host() {
          @Override
          public boolean isPredeclared(String name) {
            return names.contains(name);
          }

          @Override
          public Object call(
              String name,
              List<Object> args,
              Map<String, Object> kwargs,
              StarlarkEngine.Location location) {
            calls.add(name);
            return null;
          }
        };
    try (var cache = StarlarkEngine.BuildCache.constrained(2)) {
      cache.execute("BUILD", "print(struct(), depset())", names, host);
    }
    assertEquals(List.of("struct", "depset", "print"), calls);
  }
}
