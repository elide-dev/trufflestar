package dev.trufflestar;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.StringJoiner;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.Source;
import org.graalvm.polyglot.SourceSection;
import org.graalvm.polyglot.Value;

/** Evaluate explicitly supplied modules and print the BUILD file's declared targets. */
public final class Main {
  private Main() {}

  public static void main(String[] args) {
    boolean typeSyntax = args.length > 0 && args[0].equals("--experimental_starlark_type_syntax");
    if (typeSyntax) args = Arrays.copyOfRange(args, 1, args.length);
    if (args.length == 0 || (args[0].equals("--package") && args.length != 3)) {
      System.err.println(
          "usage: trufflestar [--experimental_starlark_type_syntax] "
              + "(BUILD_FILE [defs.bzl ...] | --package WORKSPACE PACKAGE)");
      System.exit(2);
    }
    try {
      if (args[0].equals("--package")) {
        var targets = PackageHost.evaluate(path(args[1]), args[2], typeSyntax);
        targets.forEach((name, srcs) -> {
          var files = new StringJoiner(", ", "[", "]");
          srcs.forEach(file -> files.add(quote(file)));
          print(quote(name), files);
        });
      } else {
        explicit(args, typeSyntax);
      }
    } catch (StarlarkEngine.EvaluationException e) {
      var location = e.location();
      System.err.printf(
          "%s:%d:%d: %s%n", location.file(), location.line(), location.column(), e.getMessage());
      System.exit(1);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      System.err.println("evaluation interrupted");
      System.exit(130);
    } catch (IOException e) {
      System.err.println(e.getMessage());
      System.exit(1);
    }
  }

  private static void explicit(String[] args, boolean typeSyntax) throws IOException {
    try (Context context = StarlarkEngine.standalone(typeSyntax).build()) {
      for (int i = 1; i < args.length; i++) {
        if (!args[i].endsWith(".bzl")) throw new IOException("expected a .bzl module: " + args[i]);
        context.eval(source(args[i]));
      }
      Value targets = context.eval(source(args[0]));
      for (long i = 0; i < targets.getArraySize(); i++) {
        Value target = targets.getArrayElement(i);
        String name = quote(target.getMember("name").asString());
        Value srcs = target.getMember("srcs");
        StringJoiner files = new StringJoiner(", ", "[", "]");
        for (long j = 0; j < srcs.getArraySize(); j++) {
          files.add(quote(srcs.getArrayElement(j).asString()));
        }
        print(name, files);
      }
    } catch (PolyglotException e) {
      SourceSection location = e.getSourceLocation();
      if (location != null && location.hasColumns()) {
        System.err.printf(
            "%s:%d:%d: ",
            location.getSource().getName(), location.getStartLine(), location.getStartColumn());
      }
      System.err.println(e.getMessage());
      System.exit(1);
    }
  }

  private static void print(String name, StringJoiner files) {
    System.out.printf("filegroup(name = %s, srcs = %s)%n", name, files);
  }

  private static Path path(String file) {
    // bazel run starts in the runfiles tree. Resolve arguments from the caller's directory.
    String cwd = System.getenv("BUILD_WORKING_DIRECTORY");
    return cwd == null ? Path.of(file) : Path.of(cwd).resolve(file);
  }

  private static Source source(String file) throws IOException {
    Path path = path(file);
    return Source.newBuilder("starlark", Files.readString(path), path.getFileName().toString())
        .buildLiteral();
  }

  // Use the same double-quoted Starlark literals as the starlark-go oracle.
  private static String quote(String s) {
    StringBuilder out = new StringBuilder("\"");
    for (int i = 0; i < s.length(); ) {
      int c = s.codePointAt(i);
      i += Character.charCount(c);
      switch (c) {
        case '"', '\\' -> out.append('\\').appendCodePoint(c);
        case 7 -> out.append("\\a");
        case '\b' -> out.append("\\b");
        case '\f' -> out.append("\\f");
        case '\n' -> out.append("\\n");
        case '\r' -> out.append("\\r");
        case '\t' -> out.append("\\t");
        case 11 -> out.append("\\v");
        case ' ' -> out.append(' ');
        default -> {
          switch (Character.getType(c)) {
            case Character.CONTROL,
                Character.FORMAT,
                Character.PRIVATE_USE,
                Character.SURROGATE,
                Character.UNASSIGNED,
                Character.SPACE_SEPARATOR,
                Character.LINE_SEPARATOR,
                Character.PARAGRAPH_SEPARATOR ->
                out.append(
                    String.format(c < 128 ? "\\x%02x" : c <= 0xffff ? "\\u%04x" : "\\U%08x", c));
            default -> out.appendCodePoint(c);
          }
        }
      }
    }
    return out.append('"').toString();
  }
}
