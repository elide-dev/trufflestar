package dev.trufflestar;

import com.oracle.graal.python.pegparser.sst.*;
import com.oracle.truffle.api.source.Source;
import com.oracle.truffle.api.source.SourceSection;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * A single, in-memory Starlark document. The front end supplies syntax and source locations. Keep
 * resolution local: even a load is just a declaration, never a request for another file.
 */
final class EditorDocument {
  private final String uri;
  private final String text;
  private final Source source;
  private final int[] lines;
  private final Scope module = new Scope(null);
  private final List<Region> regions = new ArrayList<>();
  private final BitSet strings = new BitSet();
  private int repairedLine = -1;
  private final Map<Integer, Scope> names = new LinkedHashMap<>();
  private final List<Map<String, Object>> diagnostics = new ArrayList<>();

  private static final List<String> BUILTINS =
      List.of(
          "abs(x)",
          "all(iterable)",
          "any(iterable)",
          "bool(x=False)",
          "depset(direct=None, order=\"default\", *, transitive=None)",
          "dict(*args, **kwargs)",
          "dir(x)",
          "enumerate(list, start=0)",
          "fail(*args, sep=\" \")",
          "filegroup(*, name, srcs)",
          "float(x=0)",
          "getattr(x, name[, default])",
          "glob(include, *, exclude=[], allow_empty=False)",
          "hasattr(x, name)",
          "hash(value)",
          "int(x, base=10)",
          "len(x)",
          "list(iterable=[])",
          "load(module, *symbols, **aliases)",
          "max(*args, key=None)",
          "min(*args, key=None)",
          "print(*args, sep=\" \")",
          "range(stop) or range(start, stop[, step])",
          "repr(x)",
          "reversed(sequence)",
          "set(elements=[], /)",
          "sorted(iterable, *, key=None, reverse=False)",
          "str(x)",
          "struct(**kwargs)",
          "tuple(iterable)",
          "type(x)",
          "zip(*iterables)");

  EditorDocument(String uri, String text) {
    this.uri = uri;
    this.text = text;
    source = source(text);
    // Preserve a final empty line, including when the editor sends CRLF.
    var starts = new ArrayList<Integer>();
    starts.add(0);
    for (int i = 0; i < text.length(); i++) {
      if (text.charAt(i) == '\r') {
        if (i + 1 < text.length() && text.charAt(i + 1) == '\n') i++;
      } else if (text.charAt(i) != '\n') continue;
      starts.add(i + 1);
    }
    lines = starts.stream().mapToInt(Integer::intValue).toArray();
    try {
      ModTy.Module parsed;
      try {
        parsed = Frontend.parse(source);
      } catch (StarException error) {
        var at = error.getSourceLocation();
        report(at.getCharIndex(), at.getCharEndIndex(), error.getMessage());
        // While typing an incomplete call or member access, keep other declarations usable.
        // Replace just the offending line with an expression, preserving indentation and offsets.
        int line = lineAt(at.getCharIndex());
        int start = lines[line];
        int end = lineEnd(line);
        while (start < end && Character.isWhitespace(text.charAt(start))) start++;
        if (start == end) return;
        String repaired =
            text.substring(0, start) + "0" + " ".repeat(end - start - 1) + text.substring(end);
        try {
          parsed = Frontend.parse(source(repaired));
          repairedLine = line;
        } catch (StarException ignored) {
          return;
        }
      }
      module.statements(parsed.body);
    } catch (StackOverflowError overflow) {
      // Avoid exposing a partially visited tree to later requests.
      names.clear();
      regions.clear();
      module.bindings.clear();
      report(0, 0, "Document nesting is too deep");
    }
  }

  private Source source(String contents) {
    return Source.newBuilder("starlark", contents, uri).cached(false).build();
  }

  private void report(int start, int end, String message) {
    diagnostics.add(
        Map.of(
            "range",
            range(start, end),
            "severity",
            1,
            "source",
            "trufflestar",
            "message",
            message));
  }

  List<Map<String, Object>> diagnostics() {
    return List.copyOf(diagnostics);
  }

  List<Map<String, Object>> symbols() {
    return module.symbols();
  }

  Map<String, Object> definition(int line, int character) {
    int at = wordStart(offset(line, character));
    Scope scope = names.get(at);
    if (scope == null) return null;
    Binding binding = scope.resolve(word(at));
    if (binding == null) return null;
    return Map.of("uri", uri, "range", binding.selection());
  }

  Map<String, Object> hover(int line, int character) {
    int at = wordStart(offset(line, character));
    Scope scope = names.get(at);
    if (scope == null) return null;
    String name = word(at);
    Binding binding = scope.resolve(name);
    String info = binding == null ? null : binding.detail;
    if (binding == null) {
      for (var signature : BUILTINS) if (signature.startsWith(name + "(")) info = signature;
    }
    if (info == null) return null;
    return Map.of(
        "contents",
        Map.of("kind", "plaintext", "value", info),
        "range",
        range(at, at + name.length()));
  }

  List<Map<String, Object>> completions(int line, int character) {
    int cursor = offset(line, character);
    if (cursor < 0) return List.of();
    int comment = text.lastIndexOf('#', cursor - 1);
    if (strings.get(cursor) || (comment >= lines[line] && !strings.get(comment))) return List.of();
    int start = wordStart(cursor);
    String prefix = text.substring(start, cursor);
    Scope scope = module;
    for (var region : regions) {
      if (region.start <= cursor && cursor <= region.end) scope = region.scope;
    }
    var result = new TreeMap<String, Map<String, Object>>();
    boolean member = start > 0 && text.charAt(start - 1) == '.';
    if (member) {
      if (!text.substring(wordStart(start - 1), start - 1).equals("native")
          || scope.resolve("native") != null) return List.of();
    } else {
      for (var current = scope; current != null; current = current.parent) {
        for (var b : current.bindings.values()) {
          if (b.name.startsWith(prefix))
            result.putIfAbsent(b.name, completion(b.name, b.detail, b.children != null));
        }
      }
    }
    for (var signature : BUILTINS) {
      String name = signature.substring(0, signature.indexOf('('));
      if (member && !name.equals("glob") && !name.equals("filegroup")) continue;
      if (name.startsWith(prefix)) result.putIfAbsent(name, completion(name, signature, true));
    }
    return List.copyOf(result.values());
  }

  private static Map<String, Object> completion(String name, String detail, boolean function) {
    int newline = detail.indexOf('\n');
    return Map.of(
        "label",
        name,
        "kind",
        function ? 3 : 6,
        "detail",
        newline < 0 ? detail : detail.substring(0, newline));
  }

  private int lineAt(int offset) {
    int n = Arrays.binarySearch(lines, offset);
    return n < 0 ? -n - 2 : n;
  }

  private int lineEnd(int line) {
    if (line + 1 >= lines.length) return text.length();
    int end = lines[line + 1] - 1;
    return end > lines[line] && text.charAt(end - 1) == '\r' ? end - 1 : end;
  }

  private int offset(int line, int character) {
    if (line < 0 || line >= lines.length || character < 0) return -1;
    return lines[line] + Math.min(character, lineEnd(line) - lines[line]);
  }

  private static boolean identifier(char c) {
    return c == '_' || c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9';
  }

  private int wordStart(int offset) {
    while (offset > 0 && identifier(text.charAt(offset - 1))) offset--;
    return offset;
  }

  private String word(int start) {
    int end = start;
    while (end < text.length() && identifier(text.charAt(end))) end++;
    return text.substring(start, end);
  }

  private Map<String, Integer> position(int offset) {
    int line = lineAt(offset);
    return Map.of("line", line, "character", Math.min(lineEnd(line), offset) - lines[line]);
  }

  private Map<String, Object> range(int start, int end) {
    return Map.of("start", position(start), "end", position(end));
  }

  private SourceSection at(SSTNode node) {
    return Frontend.section(source, node.getSourceRange());
  }

  private static <T> List<T> items(T[] values) {
    return values == null ? List.of() : Arrays.asList(values);
  }

  private static String string(ExprTy expr) {
    if (expr instanceof ExprTy.Constant c && c.value.kind == ConstantValue.Kind.CODEPOINTS)
      return c.value.getCodePoints().toJavaString();
    return null;
  }

  private record Region(int start, int end, Scope scope) {}

  private record Binding(
      String name,
      String detail,
      Map<String, Object> selection,
      SourceSection declaration,
      Scope children) {}

  private final class Scope {
    private final Scope parent;
    private final Map<String, Binding> bindings = new LinkedHashMap<>();

    Scope(Scope parent) {
      this.parent = parent;
    }

    private void cover(SSTNode first, SSTNode last) {
      int end = at(last).getCharEndIndex();
      // A replacement expression occupies a single column of the line being edited.
      if (lineAt(end) == repairedLine) end = lineEnd(repairedLine);
      regions.add(new Region(at(first).getCharIndex(), end, this));
    }

    private void declare(String name, String detail, SSTNode node, int start, Scope children) {
      names.put(start, this);
      bindings.putIfAbsent(
          name, new Binding(name, detail, range(start, start + name.length()), at(node), children));
    }

    private Binding resolve(String name) {
      for (Scope scope = this; scope != null; scope = scope.parent) {
        var binding = scope.bindings.get(name);
        if (binding != null) return binding;
      }
      return null;
    }

    private List<Map<String, Object>> symbols() {
      var result = new ArrayList<Map<String, Object>>();
      for (var binding : bindings.values()) {
        var symbol = new LinkedHashMap<String, Object>();
        symbol.put("name", binding.name);
        symbol.put("kind", binding.children == null ? 13 : 12);
        symbol.put(
            "range",
            range(binding.declaration.getCharIndex(), binding.declaration.getCharEndIndex()));
        symbol.put("selectionRange", binding.selection);
        if (binding.children != null) symbol.put("children", binding.children.symbols());
        result.add(symbol);
      }
      return List.copyOf(result);
    }

    private void statements(StmtTy[] statements) {
      for (var stmt : items(statements)) {
        switch (stmt) {
          case StmtTy.FunctionDef def -> {
            var local = new Scope(this);
            var first = def.body[0];
            int from = at(def).getCharIndex();
            int start = text.indexOf(def.name, from + 3);
            String header = text.substring(from, at(first).getCharIndex());
            String detail = header.substring(0, header.lastIndexOf(')') + 1);
            if (first instanceof StmtTy.Expr doc && string(doc.value) != null)
              detail += "\n\n" + string(doc.value).strip();
            declare(def.name, detail, def, start, local);
            local.parameters(def.args);
            local.cover(first, def);
            local.statements(def.body);
          }
          case StmtTy.Assign a -> {
            for (var target : items(a.targets)) bind(target, stmt);
            expression(a.value);
          }
          case StmtTy.AugAssign a -> {
            bind(a.target, stmt);
            expression(a.value);
          }
          case StmtTy.For loop -> {
            bind(loop.target, loop.target);
            expression(loop.iter);
            statements(loop.body);
          }
          case StmtTy.If branch -> {
            expression(branch.test);
            statements(branch.body);
            statements(branch.orElse);
          }
          case StmtTy.Return ret -> expression(ret.value);
          case StmtTy.Expr e -> {
            if (e.value instanceof ExprTy.Call call
                && call.func instanceof ExprTy.Name n
                && n.id.equals("load")) load(call);
            expression(e.value);
          }
          default -> {}
        }
      }
    }

    private void load(ExprTy.Call call) {
      var args = items(call.args);
      if (args.isEmpty()) return;
      String label = string(args.getFirst());
      if (label == null) return;
      for (var arg : args.subList(1, args.size())) {
        String name = string(arg);
        if (name == null || name.isEmpty()) continue;
        String literal = at(arg).getCharacters().toString();
        int index = literal.indexOf(name, literal.startsWith("r") ? 2 : 1);
        if (index >= 0)
          declare(name, name + " from " + label, arg, at(arg).getCharIndex() + index, null);
      }
      for (var kw : items(call.keywords)) {
        String name = string(kw.value);
        if (kw.arg != null && name != null)
          declare(
              kw.arg, kw.arg + " = " + name + " from " + label, kw, at(kw).getCharIndex(), null);
      }
    }

    private void parameters(ArgumentsTy args) {
      for (var arg : items(args.args)) parameter(arg);
      if (args.varArg != null) parameter(args.varArg);
      for (var arg : items(args.kwOnlyArgs)) parameter(arg);
      if (args.kwArg != null) parameter(args.kwArg);
      parent.expressions(args.defaults);
      parent.expressions(args.kwDefaults);
    }

    private void parameter(ArgTy arg) {
      declare(arg.arg, "parameter " + arg.arg, arg, at(arg).getCharIndex(), null);
    }

    private void bind(ExprTy target, SSTNode statement) {
      if (target instanceof ExprTy.Name n) {
        var declaration = at(statement);
        String detail = n.id + " (variable)";
        if (statement instanceof StmtTy.Assign
            && declaration.getStartLine() == declaration.getEndLine()
            && declaration.getCharLength() <= 120) {
          detail = declaration.getCharacters().toString();
        }
        declare(n.id, detail, statement, at(n).getCharIndex(), null);
      } else if (target instanceof ExprTy.Tuple t) {
        for (var item : items(t.elements)) bind(item, item);
      } else if (target instanceof ExprTy.List l) {
        for (var item : items(l.elements)) bind(item, item);
      } else {
        expression(target);
      }
    }

    private void comprehension(ExprTy node, ComprehensionTy[] clauses, ExprTy... elements) {
      var inner = new Scope(this);
      inner.cover(node, node);
      for (var clause : items(clauses)) {
        // The first iterable is resolved outside the comprehension's temporary bindings.
        Scope scope = clause == clauses[0] ? this : inner;
        if (scope == this) cover(clause.iter, clause.iter);
        scope.expression(clause.iter);
        inner.bind(clause.target, clause.target);
        inner.expressions(clause.ifs);
      }
      inner.expressions(elements);
    }

    private void expressions(ExprTy[] values) {
      for (var value : items(values)) expression(value);
    }

    private void expression(ExprTy value) {
      if (value == null) return;
      switch (value) {
        case ExprTy.Name n -> names.put(at(n).getCharIndex(), this);
        case ExprTy.Constant c -> {
          if (c.value.kind == ConstantValue.Kind.CODEPOINTS) {
            var section = at(c);
            strings.set(section.getCharIndex() + 1, section.getCharEndIndex());
          }
        }
        case ExprTy.Call call -> {
          expression(call.func);
          expressions(call.args);
          for (var kw : items(call.keywords)) expression(kw.value);
        }
        case ExprTy.Lambda l -> {
          var local = new Scope(this);
          local.parameters(l.args);
          local.cover(l.body, l.body);
          local.expression(l.body);
        }
        case ExprTy.ListComp c -> comprehension(c, c.generators, c.element);
        case ExprTy.DictComp c -> comprehension(c, c.generators, c.key, c.value);
        case ExprTy.List l -> expressions(l.elements);
        case ExprTy.Tuple t -> expressions(t.elements);
        case ExprTy.Dict d -> {
          expressions(d.keys);
          expressions(d.values);
        }
        case ExprTy.Attribute a -> expression(a.value);
        case ExprTy.Subscript s -> {
          expression(s.value);
          expression(s.slice);
        }
        case ExprTy.Slice s -> {
          expression(s.lower);
          expression(s.upper);
          expression(s.step);
        }
        case ExprTy.BinOp b -> {
          expression(b.left);
          expression(b.right);
        }
        case ExprTy.BoolOp b -> expressions(b.values);
        case ExprTy.Compare c -> {
          expression(c.left);
          expressions(c.comparators);
        }
        case ExprTy.IfExp e -> {
          expression(e.test);
          expression(e.body);
          expression(e.orElse);
        }
        case ExprTy.UnaryOp u -> expression(u.operand);
        case ExprTy.Starred s -> expression(s.value);
        default -> {}
      }
    }
  }
}
