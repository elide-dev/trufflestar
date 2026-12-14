package dev.trufflestar.bazel;

import com.google.common.collect.ImmutableMap;
import com.google.devtools.build.lib.cmdline.Label;
import com.google.devtools.build.lib.cmdline.RepositoryMapping;
import com.google.devtools.build.lib.cmdline.RepositoryName;
import com.google.devtools.build.lib.collect.nestedset.Depset;
import com.google.devtools.build.lib.collect.nestedset.Order;
import com.google.devtools.build.lib.packages.StarlarkProvider;
import com.google.devtools.build.lib.packages.StructProvider;
import com.google.devtools.build.lib.skyframe.BzlLoadValue;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.starlark.java.eval.Dict;
import net.starlark.java.eval.EvalException;
import net.starlark.java.eval.Module;
import net.starlark.java.eval.Mutability;
import net.starlark.java.eval.Starlark;
import net.starlark.java.eval.StarlarkCallable;
import net.starlark.java.eval.StarlarkSemantics;
import net.starlark.java.eval.StarlarkThread;
import net.starlark.java.eval.Tuple;
import net.starlark.java.syntax.FileOptions;
import net.starlark.java.syntax.Location;
import net.starlark.java.syntax.ParserInput;
import net.starlark.java.syntax.SyntaxError;

/** Run each BUILD fragment twice against the same frozen .bzl module, with fresh package state. */
public final class BazelCases {
  private static final StarlarkSemantics SEMANTICS = StarlarkSemantics.DEFAULT;
  private static final String FILE = "pkg/BUILD.bazel";

  // Resolve the same apparent repository in two owners before crossing the guest boundary.
  private static Label.PackageContext context(String owner, String dependency) throws Exception {
    var pkg = Label.parseCanonical(owner).getPackageIdentifier();
    var mapping =
        RepositoryMapping.create(
            ImmutableMap.of("dep", RepositoryName.create(dependency)), pkg.getRepository());
    return Label.PackageContext.of(pkg, mapping);
  }

  private static Module extension() throws Exception {
    try (var mu = Mutability.create("defs")) {
      var owner = context("@@tools+//defs:defs.bzl", "library+");
      var key = BzlLoadValue.keyForBuild(Label.parseCanonical("//pkg:defs.bzl"));
      var info =
          StarlarkProvider.builder(Location.fromFile("pkg/defs.bzl"))
              .setSchema(List.of("name", "files", "run"))
              .buildExported(new StarlarkProvider.Key(key, "Info"));
      var files =
          Depset.fromDirectAndTransitive(
              Order.STABLE_ORDER, List.of("a", "b", "a"), List.of(), true);
      var module =
          Module.withPredeclared(
              SEMANTICS,
              Map.of(
                  "label", Label.parseCanonical("//pkg:item"),
                  "local", Label.parseWithPackageContext(":item", owner),
                  "mapped", Label.parseWithPackageContext("@dep//pkg:item", owner),
                  "external", Label.parseCanonical("@@library+//pkg:item"),
                  "hidden", Label.parseWithPackageContext("@missing//pkg:item", owner),
                  "info", info,
                  "files", files,
                  "struct", StructProvider.STRUCT));
      Starlark.execFile(
          ParserInput.fromString(
              """
              ITEM = label
              LOCAL = local
              MAPPED = mapped
              EXTERNAL = external
              HIDDEN = hidden
              def label_table(value):
                  return {MAPPED: value, LOCAL: MAPPED}
              def lookup_label(table):
                  return table[EXTERNAL]
              PAIR = ("one", "two")
              META = struct(name = "hello")
              FROZEN_BOX = struct(xs = ["safe"])
              FROZEN_DICT = {"safe": True}
              def mutate(xs):
                  xs.append("extra")
              def mutate_box(box):
                  mutate(box["xs"])
              def count(xs):
                  return len(xs)
              def insert(d):
                  d["new"] = True
              def replace(box, alias):
                  old = box["xs"]
                  old.append(None)
                  box["xs"] = ["new"]
                  box["alias"] = alias
                  return {"old": old, "fresh": box["xs"]}
              RECURSIVE = []
              RECURSIVE.append(RECURSIVE)
              def make_recursive():
                  xs = []
                  t = (xs,)
                  xs.append(t)
                  return t
              def link(xs):
                  xs.append(xs)
              def make():
                  xs = []
                  return [xs, xs]
              def emit(prefix):
                  return prefix + "_suffix"
              Info = info
              FILES = files
              DATA = Info(name = "pkg", files = FILES, run = emit)
              BOX = struct(data = DATA, create = Info, meta = META, label = MAPPED)
              def make_box(xs):
                  return struct(xs = xs, run = emit)
              def mutate_struct(box):
                  box.xs.append("extra")
              def mutate_nested(info):
                  info.files.xs.append("nested")
              def apply(fn, arg):
                  return fn(arg)
              def echo(x):
                  return x
              """,
              "pkg/defs.bzl"),
          FileOptions.DEFAULT,
          module,
          StarlarkThread.createTransient(mu, SEMANTICS));
      return module;
    }
  }

  private static String evaluate(String source, Module defs, boolean guest) throws Exception {
    // The expression evaluator accepts lambdas. Bazel's package syntax checker rejects
    // function definitions in BUILD files, so exercise those cases in script mode.
    String file = source.lines().anyMatch("# dialect script"::equals) ? "pkg/case.star" : FILE;
    try (var mu = Mutability.create("BUILD")) {
      var thread = StarlarkThread.createTransient(mu, SEMANTICS);
      var loaded = Map.of(":defs.bzl", defs);
      thread.setLoader(loaded::get);
      var results = new ArrayList<String>();
      var capture =
          new StarlarkCallable() {
            @Override
            public String getName() {
              return "capture";
            }

            @Override
            public Object call(StarlarkThread t, Tuple args, Dict<String, Object> kwargs) {
              if (args.size() != 1 || !kwargs.isEmpty() || !results.isEmpty()) {
                throw new AssertionError("expected one capture(value) per case");
              }
              results.add(Starlark.repr(args.get(0)));
              return Starlark.NONE;
            }
          };
      var checkLabel =
          new StarlarkCallable() {
            @Override
            public String getName() {
              return "check_label";
            }

            @Override
            public Object call(StarlarkThread t, Tuple args, Dict<String, Object> kwargs)
                throws EvalException {
              Object original = defs.getGlobal((String) args.get(0));
              if (!(original instanceof Label label) || label != args.get(1))
                throw new AssertionError("lost original Bazel label");
              return label.getRepoName();
            }
          };
      var checkIdentity =
          new StarlarkCallable() {
            @Override
            public String getName() {
              return "check_identity";
            }

            @Override
            public Object call(StarlarkThread t, Tuple args, Dict<String, Object> kwargs) {
              if (args.size() != 2 || args.get(1) != defs.getGlobal((String) args.get(0)))
                throw new AssertionError("lost original Bazel identity: " + args.get(0));
              return true;
            }
          };
      var caller = context("//pkg:BUILD.bazel", "other+");
      var module =
          Module.withPredeclared(
              SEMANTICS,
              Map.of(
                  "capture",
                  capture,
                  "check_label",
                  checkLabel,
                  "check_identity",
                  checkIdentity,
                  "CALLER_LOCAL",
                  Label.parseWithPackageContext(":item", caller),
                  "CALLER_MAPPED",
                  Label.parseWithPackageContext("@dep//pkg:item", caller)));
      try {
        if (guest) {
          BazelBuildEvaluator.execute(file, source, module, thread, loaded);
        } else {
          Starlark.execFile(
              ParserInput.fromString(source, file), FileOptions.DEFAULT, module, thread);
        }
      } catch (SyntaxError.Exception e) {
        if (!source.lines().anyMatch("# syntax"::equals)) throw e;
        // Stock can recover and report several diagnostics. Compare its first failure.
        var first = e.errors().getFirst();
        return "error "
            + first.location().line()
            + ":"
            + first.location().column()
            + " "
            + first.message();
      } catch (EvalException e) {
        if (!results.isEmpty()) throw new AssertionError("error after capture", e);
        if (source.lines().anyMatch("# syntax"::equals)) {
          if (!(e.getCause() instanceof dev.trufflestar.StarlarkEngine.EvaluationException cause)
              || !cause.isSyntaxError()) throw e;
          var at = cause.location();
          return "error " + at.line() + ":" + at.column() + " " + cause.getMessage();
        }
        return "error " + e.getMessage();
      }
      if (results.size() != 1) throw new AssertionError("missing capture(value)");
      return "value " + results.get(0);
    }
  }

  // Missing struct fields include a second diagnostic line listing available attributes.
  private static String missingField(Module defs, boolean guest) throws Exception {
    String source = "load(':defs.bzl', 'BOX')\nBOX.data.unknown(fail('evaluated argument'))";
    try (var mu = Mutability.create("missing field")) {
      var thread = StarlarkThread.createTransient(mu, SEMANTICS);
      var loaded = Map.of(":defs.bzl", defs);
      thread.setLoader(loaded::get);
      var module = Module.withPredeclared(SEMANTICS, Map.of());
      try {
        if (guest) {
          BazelBuildEvaluator.execute(FILE, source, module, thread, loaded);
        } else {
          Starlark.execFile(
              ParserInput.fromString(source, FILE), FileOptions.DEFAULT, module, thread);
        }
        throw new AssertionError("accepted a missing provider field");
      } catch (EvalException error) {
        String stack = error.getMessageWithStack();
        if (!stack.contains("line 2, column 9")
            || !stack.contains("unknown")
            || !stack.contains("Available attributes:")) throw new AssertionError(stack);
        return stack;
      }
    }
  }

  public static void main(String[] args) throws Exception {
    List<Path> paths;
    try (var input = Files.list(Path.of(args[0]))) {
      paths = input.filter(p -> p.toString().endsWith(".star")).sorted().toList();
    }
    if (paths.isEmpty()) throw new AssertionError("no Bazel parity cases");
    var defs = extension();
    if (!missingField(defs, false).equals(missingField(defs, true)))
      throw new AssertionError("provider field diagnostics differ");
    int gaps = 0;
    var failures = new ArrayList<String>();
    for (var path : paths) {
      String source = Files.readString(path);
      String expected = evaluate(source, defs, false);
      String actual = evaluate(source, defs, true);
      String gap = source.lines().filter(s -> s.startsWith("# gap ")).findFirst().orElse("");
      String name = path.getFileName().toString();
      if (!source.lines().findFirst().orElseThrow().equals("# bazel " + expected)) {
        failures.add(name + " reference changed: " + expected);
      } else if (actual.equals(expected)) {
        if (!gap.isEmpty()) failures.add(name + " now matches Bazel. Remove its gap line.");
      } else if (!gap.equals("# gap " + actual)) {
        failures.add(name + " Bazel " + expected + ", TruffleStar " + actual);
      } else {
        gaps++;
        System.out.println("OPEN " + name + " Bazel " + expected + ", TruffleStar " + actual);
      }
    }
    if (!failures.isEmpty()) throw new AssertionError(String.join("\n", failures));
    System.out.printf("Bazel parity: %d matched, %d known gaps%n", paths.size() - gaps, gaps);
  }
}
