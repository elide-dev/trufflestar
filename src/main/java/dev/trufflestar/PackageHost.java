package dev.trufflestar;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

import dev.trufflestar.StarlarkEngine.EvaluationException;
import dev.trufflestar.StarlarkEngine.HostException;
import dev.trufflestar.StarlarkEngine.Location;
import dev.trufflestar.StarlarkEngine.ModuleSource;
import java.io.IOException;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Standalone filesystem host for a single local package. Bazel integrations supply their own host.
 */
public final class PackageHost implements StarlarkEngine.Host {
  private final Path workspace;
  private final Path directory;
  private final Map<String, List<String>> targets = new LinkedHashMap<>();
  private final Map<String, ModuleSource> sources = new LinkedHashMap<>();
  private List<String> files;

  PackageHost(Path workspace, String packageName) throws IOException {
    this.workspace = workspace.toRealPath();
    directory = packageDirectory(packageName);
  }

  /** Evaluate a workspace-relative package, using the empty name for the root package. */
  public static Map<String, List<String>> evaluate(Path workspace, String packageName)
      throws IOException, EvaluationException, InterruptedException {
    return evaluate(workspace, packageName, false);
  }

  /** Interpret loaded .bzl modules with optional Bazel type syntax and no type checking. */
  public static Map<String, List<String>> evaluate(
      Path workspace, String packageName, boolean typeSyntax)
      throws IOException, EvaluationException, InterruptedException {
    var host = new PackageHost(workspace, packageName);
    Path entry = buildFile(host.directory);
    StarlarkEngine.execute(
        "//" + packageName + ":" + entry.getFileName(), Files.readString(entry), host, typeSyntax);
    return Collections.unmodifiableMap(host.targets);
  }

  private static Path buildFile(Path dir) {
    Path preferred = dir.resolve("BUILD.bazel");
    return Files.exists(preferred, NOFOLLOW_LINKS) ? preferred : dir.resolve("BUILD");
  }

  private static String[] segments(String path) throws IOException {
    String[] parts = path.split("/", -1);
    for (var part : parts) {
      if (part.isEmpty()
          || part.equals(".")
          || part.equals("..")
          || part.contains("\\")
          || part.contains(":")
          || part.indexOf(0) >= 0) {
        throw new IOException("invalid relative path: " + path);
      }
    }
    return parts;
  }

  // Resolve one component at a time. Keep logical package names for labels and
  // globs, and never accept a link target outside the standalone workspace.
  private boolean local(Path path) throws IOException {
    return !Files.isSymbolicLink(path) || path.toRealPath().startsWith(workspace);
  }

  private Path packageDirectory(String name) throws IOException {
    Path dir = workspace;
    if (!name.isEmpty()) {
      for (String part : segments(name)) {
        dir = dir.resolve(part);
        if (!Files.isDirectory(dir) || !local(dir))
          throw new IOException("invalid package directory: " + name);
      }
    }
    if (!Files.isRegularFile(buildFile(dir)) || !local(buildFile(dir)))
      throw new IOException("no BUILD file in //" + name);
    return dir;
  }

  @Override
  public ModuleSource load(String file, String label) throws HostException {
    // A relative load is relative to the calling module's package, even in a subdirectory.
    if (label.startsWith(":")) label = file.substring(0, file.indexOf(':')) + label;
    int colon = label.indexOf(':');
    if (!label.startsWith("//") || colon < 2 || !label.endsWith(".bzl")) {
      throw new HostException("expected a local .bzl label, got " + label);
    }
    if (sources.containsKey(label)) return sources.get(label);
    try {
      Path path = packageDirectory(label.substring(2, colon));
      String[] parts = segments(label.substring(colon + 1));
      for (int i = 0; i < parts.length - 1; i++) {
        path = path.resolve(parts[i]);
        if (!Files.isDirectory(path)
            || !local(path)
            || Files.exists(buildFile(path), NOFOLLOW_LINKS)) {
          throw new IOException("invalid directory or subpackage boundary");
        }
      }
      path = path.resolve(parts[parts.length - 1]);
      if (!Files.isRegularFile(path) || !local(path))
        throw new IOException("expected a regular .bzl file");
      var source = new ModuleSource(label, Files.readString(path));
      sources.put(label, source);
      return source;
    } catch (IOException | InvalidPathException e) {
      throw new HostException("cannot load " + label + ": " + e.getMessage(), e);
    }
  }

  @Override
  public boolean isPredeclared(String name) {
    return switch (name) {
      case "filegroup", "native.filegroup", "glob", "native.glob" -> true;
      default -> false;
    };
  }

  @Override
  public Object call(String name, List<Object> args, Map<String, Object> kwargs, Location location)
      throws HostException, InterruptedException {
    if (name.equals("glob") || name.equals("native.glob")) return glob(args, kwargs);
    var group = filegroup(args, kwargs);
    if (targets.putIfAbsent(group.name(), group.srcs()) != null) {
      throw new HostException("duplicate target " + group.name());
    }
    return null;
  }

  record Filegroup(String name, List<String> srcs) {}

  static Filegroup filegroup(List<Object> args, Map<String, Object> kwargs) throws HostException {
    if (!args.isEmpty()
        || !kwargs.keySet().equals(Set.of("name", "srcs"))
        || !(kwargs.get("name") instanceof String id)
        || id.isEmpty()) {
      throw new HostException("expected filegroup(name = ..., srcs = ...)");
    }
    return new Filegroup(id, strings(kwargs.get("srcs"), "filegroup srcs"));
  }

  private static List<String> strings(Object value, String argument) throws HostException {
    if (!(value instanceof List<?> items)) throw new HostException(argument + " must be a list");
    var result = new ArrayList<String>(items.size());
    for (Object item : items) {
      if (!(item instanceof String s)) throw new HostException(argument + " must contain strings");
      result.add(s);
    }
    return List.copyOf(result);
  }

  private List<String> glob(List<Object> args, Map<String, Object> kwargs)
      throws HostException, InterruptedException {
    if (args.size() > 1
        || (!args.isEmpty() && kwargs.containsKey("include"))
        || !Set.of("include", "exclude", "allow_empty").containsAll(kwargs.keySet())
        || !(kwargs.getOrDefault("allow_empty", false) instanceof Boolean allowEmpty)) {
      throw new HostException("expected glob(include, exclude = [...], allow_empty = bool)");
    }
    var includes =
        strings(
            args.isEmpty() ? kwargs.getOrDefault("include", List.of()) : args.get(0),
            "glob include");
    var excludes = strings(kwargs.getOrDefault("exclude", List.of()), "glob exclude");
    try {
      var matches = new HashSet<String>();
      for (String include : includes) {
        Pattern pattern = pattern(include);
        if (files == null) files = snapshot();
        boolean any = false;
        for (String file : files) {
          if (Thread.interrupted()) throw new InterruptedException();
          if (pattern.matcher(file).matches()) {
            matches.add(file);
            any = true;
          }
        }
        if (!any && !allowEmpty) throw new HostException("glob matched no files: " + include);
      }
      for (String exclude : excludes) matches.removeIf(pattern(exclude).asMatchPredicate());
      if (!allowEmpty && matches.isEmpty())
        throw new HostException("glob matched no files after exclusions");
      return matches.stream().map(s -> s.startsWith("@") ? ":" + s : s).sorted().toList();
    } catch (IOException e) {
      throw new HostException("glob: " + e.getMessage(), e);
    }
  }

  // A whole ** segment matches zero or more directories. A single * never crosses '/'.
  private static Pattern pattern(String glob) throws IOException {
    String[] parts = segments(glob);
    var regex = new StringBuilder();
    for (int i = 0; i < parts.length; i++) {
      String part = parts[i];
      boolean last = i == parts.length - 1;
      if (part.equals("**")) {
        regex.append(last ? ".*" : "(?:[^/]+/)*");
        continue;
      }
      if (part.contains("**")) throw new IOException("** must be a complete path segment");
      // UnixGlob treats '*' specially. Other wildcard segments require an explicit leading dot.
      if (!part.equals("*") && !part.startsWith(".")) regex.append("(?!\\.)");
      int start = 0;
      for (int j = 0; j < part.length(); j++) {
        char c = part.charAt(j);
        if (c != '*' && c != '?') continue;
        regex.append(Pattern.quote(part.substring(start, j))).append(c == '*' ? "[^/]*" : "[^/]");
        start = j + 1;
      }
      regex.append(Pattern.quote(part.substring(start)));
      if (!last) regex.append('/');
    }
    return Pattern.compile(regex.toString(), Pattern.DOTALL);
  }

  private List<String> snapshot() throws IOException {
    var result = new ArrayList<String>();
    Files.walkFileTree(
        directory,
        Set.of(FileVisitOption.FOLLOW_LINKS),
        Integer.MAX_VALUE,
        new SimpleFileVisitor<>() {
          @Override
          public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs)
              throws IOException {
            if (!local(dir)) return FileVisitResult.SKIP_SUBTREE;
            if (!dir.equals(directory) && Files.exists(buildFile(dir), NOFOLLOW_LINKS))
              return FileVisitResult.SKIP_SUBTREE;
            return FileVisitResult.CONTINUE;
          }

          @Override
          public FileVisitResult visitFile(Path file, BasicFileAttributes attrs)
              throws IOException {
            if (attrs.isRegularFile() && local(file))
              result.add(
                  directory
                      .relativize(file)
                      .toString()
                      .replace(file.getFileSystem().getSeparator(), "/"));
            return FileVisitResult.CONTINUE;
          }
        });
    return result;
  }
}
