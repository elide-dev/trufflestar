package dev.trufflestar.fuzz;

import dev.trufflestar.StarlarkEngine;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Compare a bounded stream of independent programs with the Go reference evaluator. */
public final class Differential implements StarlarkEngine.Host {
  private static final Set<String> NAMES = Set.of("capture");
  private String result;

  @Override
  public boolean isPredeclared(String name) {
    return NAMES.contains(name);
  }

  @Override
  public long maxSteps() {
    return 1000;
  }

  @Override
  public Object call(
      String name, List<Object> args, Map<String, Object> kwargs, StarlarkEngine.Location site) {
    if (result != null || !isPredeclared(name) || !kwargs.isEmpty() || args.size() != 1) {
      throw new AssertionError("Expected one capture call with one argument");
    }
    result = (String) args.get(0);
    return null;
  }

  private void verify(StarlarkEngine.BuildCache engine, String source, String expected)
      throws Exception {
    try {
      engine.execute("case.star", source + "\ncapture(repr(result))\n", NAMES, this);
    } catch (StarlarkEngine.EvaluationException error) {
      if (expected.startsWith("!")
          && !error.isSyntaxError()
          && error.getMessage().contains(expected.substring(1))) return;
      throw error;
    }
    if (!expected.equals(result)) {
      throw new AssertionError("Go expected " + expected + ", TruffleStar returned " + result);
    }
  }

  public static void main(String[] args) throws Exception {
    var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
    var header = input.readLine();
    if (header == null) throw new AssertionError("Missing fuzz input");
    var fields = header.split(" ");
    String seed = fields[0];
    int start = Integer.parseInt(fields[1]);
    int count = Integer.parseInt(fields[2]);
    if (count < 1) throw new AssertionError("Empty fuzz run");
    try (var engine = new StarlarkEngine.BuildCache()) {
      for (int i = 0; i < count; i++) {
        String line = input.readLine();
        if (line == null) throw new AssertionError("Truncated fuzz run at case " + (start + i));
        String[] pair = line.split("\t", 2);
        String source = new String(Base64.getDecoder().decode(pair[0]), StandardCharsets.UTF_8);
        String expected = pair[1];
        try {
          new Differential().verify(engine, source, expected);
        } catch (Exception | Error failure) {
          System.err.printf(
              "Replay with tools/fuzz/check --seed %s --start %d --cases 1%n%s%n",
              seed, start + i, source);
          throw failure;
        }
      }
      if (input.readLine() != null) throw new AssertionError("Extra fuzz cases");
    }
    System.out.printf("Matched starlark-go on %d cases (seed %s, start %d)%n", count, seed, start);
  }
}
