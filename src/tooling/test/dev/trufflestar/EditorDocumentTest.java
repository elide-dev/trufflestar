package dev.trufflestar;

import static org.junit.Assert.*;

import java.util.List;
import java.util.Map;
import org.junit.Test;

public final class EditorDocumentTest {
  private static final String URI = "untitled:demo.bzl";

  private static Map<String, Object> range(int line, int from, int to) {
    return Map.of(
        "start",
        Map.of("line", line, "character", from),
        "end",
        Map.of("line", line, "character", to));
  }

  private static Map<String, Object> location(int line, int from, int to) {
    return Map.of("uri", URI, "range", range(line, from, to));
  }

  private static List<Object> labels(EditorDocument doc, int line, int column) {
    return doc.completions(line, column).stream().map(c -> c.get("label")).toList();
  }

  @Test
  public void declarationsUseLexicalScopesAndExactSelectionRanges() {
    var doc =
        new EditorDocument(
            URI,
            """
            name = "world"
            def greet(name=name):
                "Return a friendly greeting."
                prefix = "hello"
                return prefix + name

            result = greet(name)
            """);
    assertEquals(List.of(), doc.diagnostics());
    assertEquals(
        List.of("name", "greet", "result"),
        doc.symbols().stream().map(s -> s.get("name")).toList());
    var function = doc.symbols().get(1);
    assertEquals(12, function.get("kind"));
    assertEquals(range(1, 4, 9), function.get("selectionRange"));
    assertEquals(2, ((List<?>) function.get("children")).size());
    assertEquals(location(0, 0, 4), doc.definition(1, 16));
    assertEquals(location(1, 10, 14), doc.definition(4, 21));
    assertEquals(location(3, 4, 10), doc.definition(4, 14));
    assertEquals(location(1, 4, 9), doc.definition(6, 11));
    assertEquals(location(0, 0, 4), doc.definition(6, 17));
    assertEquals(
        Map.of("kind", "plaintext", "value", "name = \"world\""), doc.hover(6, 17).get("contents"));
    assertEquals(
        Map.of("kind", "plaintext", "value", "def greet(name=name)\n\nReturn a friendly greeting."),
        doc.hover(6, 10).get("contents"));
    assertEquals(range(6, 9, 14), doc.hover(6, 10).get("range"));
    assertTrue(labels(doc, 4, 12).contains("prefix"));
    assertFalse(labels(doc, 7, 0).contains("prefix"));
    assertEquals(List.of("greet"), labels(doc, 6, 12));
  }

  @Test
  public void importsAndUnknownHostsAreNeverExecuted() {
    var doc =
        new EditorDocument(
            URI,
            """
            load(":does-not-exist.bzl", "tool", alias = "exported")
            fail("not evaluated")
            unknown(alias, tool)
            """);
    assertEquals(List.of(), doc.diagnostics());
    assertEquals(location(0, 36, 41), doc.definition(2, 9));
    assertEquals(location(0, 29, 33), doc.definition(2, 17));
    assertTrue(doc.hover(2, 9).toString().contains("exported"));
    assertNull(doc.definition(2, 0));
    assertNull(doc.definition(1, 0));
    assertTrue(doc.hover(1, 0).toString().contains("fail("));
  }

  @Test
  public void comprehensionAndLambdaBindingsDoNotLeak() {
    var doc =
        new EditorDocument(
            URI,
            """
            x = [1, 2]
            y = [x for x in x]
            f = lambda x: x + 1
            z = x
            """);
    assertEquals(List.of(), doc.diagnostics());
    assertEquals(location(1, 11, 12), doc.definition(1, 5));
    assertEquals(location(0, 0, 1), doc.definition(1, 16));
    assertEquals(location(2, 11, 12), doc.definition(2, 14));
    assertEquals(location(0, 0, 1), doc.definition(3, 4));
  }

  @Test
  public void multilineBuiltinCallsKeepSignaturesWithANearbyDiagnostic() {
    var doc =
        new EditorDocument(
            URI,
            """
            print(
                struct(
                    files=depset(["x"]),
                    names=set(["y"]),
                ),
            )
            invalid = 1 +
            """);
    assertEquals(1, doc.diagnostics().size());
    var signatures =
        List.of(
            "print(*args, sep=\" \")",
            "struct(**kwargs)",
            "depset(direct=None, order=\"default\", *, transitive=None)",
            "set(elements=[], /)");
    for (int line = 0; line < signatures.size(); line++) {
      var signature = signatures.get(line);
      String name = signature.substring(0, signature.indexOf('('));
      int column = List.of(0, 4, 14, 14).get(line);
      assertEquals(
          Map.of("kind", "plaintext", "value", signature),
          doc.hover(line, column + 1).get("contents"));
      assertTrue(labels(doc, line, column + 2).contains(name));
    }
  }

  @Test
  public void reportsParserLocationsInUtf16AndKeepsSurroundingSymbols() {
    var doc = new EditorDocument(URI, "result = 3\r\nx = '😀'; K = 4\r\nshow('😀', result)\r\n");
    assertEquals(1, doc.diagnostics().size());
    var diagnostic = doc.diagnostics().getFirst();
    assertEquals(1, diagnostic.get("severity"));
    assertEquals(range(1, 10, 11), diagnostic.get("range"));
    assertTrue(diagnostic.get("message").toString().contains("invalid character"));
    assertEquals(location(0, 0, 6), doc.definition(2, 12));
    assertEquals(range(2, 11, 17), doc.hover(2, 12).get("range"));
    assertTrue(labels(doc, 3, 0).contains("result"));
  }

  @Test
  public void supportsIncompleteExpressionsWithoutTreatingTextAsReferences() {
    var doc =
        new EditorDocument(
            URI,
            """
            field = 1
            receiver.field(field="field")  # field
            native.fi
            """);
    assertNull(doc.hover(1, 10));
    assertNull(doc.definition(1, 16));
    assertNull(doc.definition(1, 23));
    assertNull(doc.definition(1, 34));
    assertTrue(labels(doc, 1, 23).isEmpty());
    assertTrue(labels(doc, 1, 34).isEmpty());
    assertEquals(List.of("filegroup"), labels(doc, 2, 9));
    assertNull(doc.definition(-1, 2));
    assertEquals(List.of(), labels(doc, 99, 5));
    var incomplete = new EditorDocument(URI, "data = 1\nmissing(");
    assertFalse(incomplete.diagnostics().isEmpty());
    assertTrue(labels(incomplete, 1, 8).contains("data"));
    var empty = new EditorDocument(URI, "");
    assertEquals(List.of(), empty.symbols());
    assertTrue(labels(empty, 0, 0).contains("len"));
  }

  @Test
  public void editingInsideAFunctionRetainsParametersAndBuiltinShadowing() {
    var doc = new EditorDocument(URI, "def f(len, *args, **kwargs):\n    incomplete(");
    assertFalse(doc.diagnostics().isEmpty());
    var suggestions = labels(doc, 1, 15);
    assertTrue(suggestions.containsAll(List.of("len", "args", "kwargs")));
    assertEquals(1, suggestions.stream().filter("len"::equals).count());
    assertTrue(doc.hover(0, 7).toString().contains("parameter len"));
    assertEquals(location(0, 12, 16), doc.definition(0, 14));
    assertEquals(location(0, 20, 26), doc.definition(0, 23));
  }

  @Test
  public void reportsMalformedInputAndCompletesAfterALiteralContainingAHash() {
    for (String text : List.of("def f(", "def f():\n", "x = 'bad\\j'", "x = 'missing", "x = 1 +")) {
      var doc = new EditorDocument(URI, text);
      assertFalse(text, doc.diagnostics().isEmpty());
    }
    var doc = new EditorDocument(URI, "name = '#'\nshow('#', na)\n");
    assertEquals(List.of("name"), labels(doc, 1, 12));
  }
}
