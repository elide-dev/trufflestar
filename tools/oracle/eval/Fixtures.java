package dev.trufflestar.eval;

import dev.trufflestar.StarlarkEngine;
import dev.trufflestar.StarlarkEngine.Callable;
import dev.trufflestar.StarlarkEngine.EvaluationException;
import dev.trufflestar.StarlarkEngine.HostException;
import dev.trufflestar.StarlarkEngine.Location;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Executes one unmodified Go testdata chunk per fresh guest context. */
public final class Fixtures implements StarlarkEngine.Host, StarlarkEngine.HostValue {
  private int assertions;

  @Override
  public long maxSteps() {
    return 10000;
  }

  @Override
  public boolean isPredeclared(String name) {
    return false;
  }

  @Override
  public Object importSymbol(String file, String label, String symbol) throws HostException {
    if (label.equals("assert.star") && symbol.equals("assert")) return this;
    throw new HostException("unexpected import: " + label + " " + symbol);
  }

  @Override
  public String typeName() {
    return "module";
  }

  @Override
  public boolean truth() {
    return true;
  }

  @Override
  public Object combine(String operator, Object other, boolean thisLeft) throws HostException {
    throw new HostException("unexpected module operator: " + operator);
  }

  @Override
  public Object attribute(String name) {
    return (Callable) (args, kwargs, loc) -> call(name, args, kwargs, loc);
  }

  @Override
  public Object call(String name, List<Object> args, Map<String, Object> kwargs, Location location)
      throws HostException {
    // Only the selected fixtures' acyclic values with matching operand types cross here.
    if (kwargs.isEmpty()
        && switch (name) {
          case "eq" -> args.size() == 2 && Objects.equals(args.get(0), args.get(1));
          case "true" -> args.equals(List.of(true));
          default -> false;
        }) {
      assertions++;
      return null;
    }
    throw new HostException("assert." + name + " failed at " + location + ": " + args);
  }

  private static String decode(String text) {
    return new String(Base64.getDecoder().decode(text), StandardCharsets.UTF_8);
  }

  private void verify(String[] fields) throws InterruptedException {
    String wanted = decode(fields[3]);
    String actual = "ok";
    try {
      StarlarkEngine.execute(fields[0] + ".star", decode(fields[1]), this);
    } catch (EvaluationException error) {
      actual =
          (error.isSyntaxError() ? "syntax " : "error ")
              + error.location().line()
              + " "
              + error.getMessage();
    }
    if (!wanted.equals(actual) || assertions != Integer.parseInt(fields[2])) {
      throw new AssertionError(
          "expected ["
              + wanted
              + "] with "
              + fields[2]
              + " assertions, got ["
              + actual
              + "] with "
              + assertions);
    }
  }

  public static void main(String[] args) throws Exception {
    var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
    int expected = Integer.parseInt(input.readLine());
    int total = 0, failed = 0;
    for (String line; (line = input.readLine()) != null; ) {
      String[] fields = line.split("\t", -1);
      total++;
      try {
        new Fixtures().verify(fields);
      } catch (AssertionError | RuntimeException ex) {
        failed++;
        System.err.println(fields[0] + ": " + ex);
      }
    }
    if (total != expected)
      throw new AssertionError("expected " + expected + " complete cases but read " + total);
    if (total == 0 || failed != 0)
      throw new AssertionError(failed + " mismatches in " + total + " cases");
    System.out.println("Go eval: " + total + " complete fixtures matched");
  }
}
