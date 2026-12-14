package dev.trufflestar;

import com.oracle.graal.python.pegparser.AbstractParser;
import com.oracle.graal.python.pegparser.InputType;
import com.oracle.graal.python.pegparser.Parser;
import com.oracle.graal.python.pegparser.ParserCallbacks;
import com.oracle.graal.python.pegparser.StarParser;
import com.oracle.graal.python.pegparser.tokenizer.SourceRange;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.Source;

/** Compare both PEG grammars and the prototype's static checks. Never run corpus code. */
public final class ParserProbe implements ParserCallbacks {
  private static final class Rejected extends RuntimeException {
    Rejected(String message) {
      super(message);
    }
  }

  @Override
  public void safePointPoll() {}

  @Override
  public void onWarning(WarningType type, SourceRange range, String message) {}

  @Override
  public RuntimeException reportIncompleteSource(int line) {
    throw new Rejected("incomplete input");
  }

  @Override
  public RuntimeException onError(ErrorType type, SourceRange range, String message) {
    throw new Rejected("line " + range.startLine + ": " + message);
  }

  private boolean accepts(String text, boolean specialize, String id, boolean verbose) {
    var flags = EnumSet.noneOf(AbstractParser.Flags.class);
    try {
      var parser =
          specialize
              ? new StarParser(text, this, InputType.FILE, flags, 10)
              : new Parser(text, this, InputType.FILE, flags, 10);
      return parser.parse() != null;
    } catch (Rejected error) {
      if (verbose && specialize) System.err.println(id + " " + error.getMessage());
      return false;
    }
  }

  private static final class Counts {
    int total;
    int python;
    int specialized;
    int lowered;
  }

  public static void main(String[] args) throws Exception {
    boolean cases = args.length == 1 && args[0].equals("--cases");
    boolean verbose = args.length == 1 && args[0].equals("--verbose");
    if (args.length > 0 && !cases && !verbose)
      throw new IllegalArgumentException("usage: tools/probe [--verbose | --cases]");
    var probe = new ParserProbe();
    Map<String, Counts> counts = new TreeMap<>();
    var sha256 = MessageDigest.getInstance("SHA-256");
    if (cases) System.out.println("case\tsha256\tgo\tpeg\tlowered");
    try (var context =
        Context.newBuilder("starlark").option("engine.WarnInterpreterOnly", "false").build()) {
      var in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
      for (String line; (line = in.readLine()) != null; ) {
        String[] fields = line.split("\\t", -1);
        boolean go = Boolean.parseBoolean(fields[2]);
        byte[] input = Base64.getDecoder().decode(fields[3]);
        String text = new String(input, StandardCharsets.UTF_8);
        var row =
            counts.computeIfAbsent(fields[0] + (go ? " accepted" : " rejected"), k -> new Counts());
        row.total++;
        if (probe.accepts(text, false, fields[1], false)) row.python++;
        boolean peg = probe.accepts(text, true, fields[1], go && verbose);
        if (peg) row.specialized++;
        String name = fields[1].substring(0, fields[1].lastIndexOf(':'));
        boolean lowered = false;
        try {
          context.parse(Source.newBuilder("starlark", text, name).cached(false).buildLiteral());
          lowered = true;
          row.lowered++;
          if (verbose)
            System.err.println(fields[1] + " lowered (" + text.length() + " UTF-16 units)");
        } catch (PolyglotException e) {
          if (!e.isSyntaxError()) throw e;
        }
        if (cases) {
          System.out.printf(
              "%s/%s\t%s\t%b\t%b\t%b%n",
              fields[0],
              fields[1],
              HexFormat.of().formatHex(sha256.digest(input)),
              go,
              peg,
              lowered);
        }
      }
    }
    if (counts.isEmpty()) throw new IllegalArgumentException("missing corpus");
    if (cases) return;
    System.out.printf(
        "%-20s %8s %10s %12s %10s%n",
        "Corpus / Go parser", "Inputs", "GraalPy", "StarParser", "Lowered");
    counts.forEach((key, row) ->
        System.out.printf(
            "%-20s %8d %10d %12d %10d%n",
            key, row.total, row.python, row.specialized, row.lowered));
  }
}
