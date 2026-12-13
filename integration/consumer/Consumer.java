package example;

import dev.trufflestar.StarlarkEngine;
import java.math.BigInteger;
import java.util.List;
import java.util.Map;

/** A downstream host can supply its own functions with no Truffle or Bazel server imports. */
public final class Consumer implements StarlarkEngine.Host {
  private int targets;

  @Override
  public boolean isPredeclared(String name) {
    return name.equals("sources") || name.equals("custom_rule");
  }

  @Override
  public Object call(
      String name,
      List<Object> args,
      Map<String, Object> kwargs,
      StarlarkEngine.Location location) {
    if (name.equals("sources") && args.equals(List.of("demo"))) return List.of("a.txt", "b.txt");
    if (name.equals("custom_rule")
        && args.isEmpty()
        && kwargs.equals(
            Map.of("name", "demo", "srcs", List.of("a.txt", "b.txt"), "count", BigInteger.TWO))
        && location.equals(new StarlarkEngine.Location("pkg/BUILD.bazel", 2, 12))) {
      targets++;
      return null;
    }
    throw new AssertionError("Unexpected call to " + name + " at " + location + " " + kwargs);
  }

  public static void main(String[] args) throws Exception {
    var host = new Consumer();
    StarlarkEngine.execute(
        "pkg/BUILD.bazel",
        """
        files = sources("demo")
        custom_rule(name = "demo", srcs = files, count = len(files))
        """,
        host);
    if (host.targets != 1) throw new AssertionError("Expected one target");
    System.out.println("External consumer evaluated one host-defined rule.");
  }
}
