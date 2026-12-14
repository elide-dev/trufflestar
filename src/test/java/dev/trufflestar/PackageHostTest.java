package dev.trufflestar;

import static org.junit.Assert.*;

import dev.trufflestar.StarlarkEngine.EvaluationException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public final class PackageHostTest {
  @Rule public final TemporaryFolder folder = new TemporaryFolder();

  private Path workspace() {
    return folder.getRoot().toPath();
  }

  private Path write(String relative, String text) throws IOException {
    var file = workspace().resolve(relative);
    Files.createDirectories(file.getParent());
    return Files.writeString(file, text);
  }

  @Test
  public void loadsUseDefiningPackageAndGlobUsesCallingPackage() throws Exception {
    write("lib/BUILD", "");
    write("lib/constants.bzl", "SUFFIX = '.txt'");
    write(
        "lib/src/groups.bzl",
        """
        load(":constants.bzl", "SUFFIX")
        def group(name):
            files = native.glob(["**/*" + SUFFIX, "*.txt"], exclude = ["**/skip.txt"])
            native.filegroup(name = name, srcs = files)
        """);
    write("app/BUILD", "fail('BUILD.bazel should take precedence')");
    write(
        "app/BUILD.bazel",
        """
        load("//lib:src/groups.bzl", "group")
        group("z")
        filegroup(name = "a", srcs = glob(["*.txt"]))
        """);
    write("app/one.txt", "");
    write("app/deep/other.txt", "");
    write("app/deep/skip.txt", "");
    write("app/nested/BUILD.bazel", "");
    write("app/nested/ignored.txt", "");
    write("app/legacy/BUILD", "");
    write("app/legacy/ignored.txt", "");
    var result = PackageHost.evaluate(workspace(), "app");
    assertEquals(List.of("z", "a"), List.copyOf(result.keySet()));
    assertEquals(List.of("deep/other.txt", "one.txt"), result.get("z"));
    assertEquals(List.of("one.txt"), result.get("a"));
    assertThrows(UnsupportedOperationException.class, () -> result.get("a").add("bad"));
    assertThrows(UnsupportedOperationException.class, result::clear);
  }

  @Test
  public void rootPackageAndEmptyGlobs() throws Exception {
    write("BUILD", "filegroup(name='root', srcs=glob(include=['*.java'], allow_empty=True))");
    assertEquals(List.of(), PackageHost.evaluate(workspace(), "").get("root"));
    write("a.txt", "");
    for (String args :
        List.of(
            "['*.txt','*.java']",
            "['*.txt'], exclude=['a.txt']",
            "['bad**pattern'], allow_empty=True",
            "['../*'], allow_empty=True")) {
      write("BUILD", "filegroup(name='root', srcs=glob(" + args + "))");
      assertThrows(EvaluationException.class, () -> PackageHost.evaluate(workspace(), ""));
    }
  }

  @Test
  public void traversalAndSubpackageBoundariesAreRejected() throws Exception {
    for (String bad : List.of("/abs", "..", "./pkg", "a//b", "pkg/../outside")) {
      assertThrows(IOException.class, () -> PackageHost.evaluate(workspace(), bad));
    }
    write("defs.bzl", "X = []");
    write("pkg/child/BUILD", "");
    write("pkg/child/defs.bzl", "X = []");
    for (String label :
        List.of(":../defs.bzl", ":child/defs.bzl", "//pkg:child/defs.bzl", "@repo//:defs.bzl")) {
      write("pkg/BUILD", "load('" + label + "', 'X')");
      assertThrows(EvaluationException.class, () -> PackageHost.evaluate(workspace(), "pkg"));
    }
  }

  @Test
  public void symlinksCannotRedirectLoadsOrGlob() throws Exception {
    var external = write("outside/hidden.bzl", "SECRET = []");
    write("inner/BUILD", "load(':linked.bzl', 'SECRET')");
    try {
      Files.createSymbolicLink(workspace().resolve("inner/linked.bzl"), external);
      Files.createSymbolicLink(workspace().resolve("inner/link"), external.getParent());
    } catch (UnsupportedOperationException e) {
      Assume.assumeNoException(e);
    }
    var inner = workspace().resolve("inner");
    assertThrows(EvaluationException.class, () -> PackageHost.evaluate(inner, ""));
    write("inner/BUILD", "load(':link/hidden.bzl', 'SECRET')");
    assertThrows(EvaluationException.class, () -> PackageHost.evaluate(inner, ""));
    write("inner/BUILD", "filegroup(name='test', srcs=glob(['**/*.bzl'], allow_empty=True))");
    assertEquals(List.of(), PackageHost.evaluate(inner, "").get("test"));
  }

  @Test
  public void internalLinksRetainLogicalNamesAndSubpackageBoundaries() throws Exception {
    var pkg = write("pkg/BUILD", "load(':link.bzl', files='fileset')\nfiles()").getParent();
    write(
        "pkg/defs.bzl",
        "def fileset():\n"
            + "    native.filegroup(name='set', srcs=native.glob(['**/*.txt'],"
            + " exclude=['**/skip.txt']))");
    write("pkg/data/a.txt", "");
    write("pkg/data/skip.txt", "");
    write("pkg/data/sub/BUILD", "");
    write("pkg/data/sub/secret.txt", "");
    try {
      Files.createSymbolicLink(pkg.resolve("link.bzl"), Path.of("defs.bzl"));
      Files.createSymbolicLink(pkg.resolve("alias"), Path.of("data"));
      Files.createSymbolicLink(pkg.resolve("direct.txt"), Path.of("data/a.txt"));
      Files.createSymbolicLink(pkg.resolve("broken.txt"), Path.of("missing"));
    } catch (UnsupportedOperationException e) {
      Assume.assumeNoException(e);
    }
    assertEquals(
        List.of("alias/a.txt", "data/a.txt", "direct.txt"),
        PackageHost.evaluate(workspace(), "pkg").get("set"));
  }
}
