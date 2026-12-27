package dev.trufflestar;

import static dev.trufflestar.FramedJson.integer;
import static dev.trufflestar.FramedJson.object;
import static dev.trufflestar.FramedJson.string;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.oracle.truffle.api.source.SourceSection;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.Source;

/** Single-launch, single-guest-thread Debug Adapter Protocol server. Stdout is protocol only. */
public final class DebugAdapter {
  private enum Phase {
    NEW,
    CONFIGURING,
    RUNNING,
    STOPPED,
    ENDING,
    ENDED
  }

  private final FramedJson transport;
  private Phase phase = Phase.NEW;
  private int seq;
  private int nextId = 1;
  private int lineBase = 1;
  private int columnBase = 1;
  private Path program;
  private Path workspace;
  private Thread worker;
  private boolean configured;
  private boolean noDebug;
  private boolean typeSyntax;
  private String stopReason;
  private int stopDepth = Integer.MAX_VALUE;
  private final Map<Path, Map<Integer, Integer>> breakpoints = new HashMap<>();
  private final Map<Path, Set<Integer>> statements = new HashMap<>();
  private final List<Map<String, Object>> stack = new ArrayList<>();
  private final Map<Integer, List<Map<String, Object>>> locals = new HashMap<>();

  DebugAdapter(InputStream input, OutputStream output) {
    transport = new FramedJson(input, output);
  }

  public static void main(String[] args) throws IOException {
    if (args.length > 1 || (args.length == 1 && !args[0].equals("--stdio"))) {
      System.err.println("Usage: trufflestar_dap [--stdio]");
      System.exit(2);
    }
    new DebugAdapter(System.in, System.out).run();
  }

  void run() throws IOException {
    try {
      while (true) {
        JsonElement request = transport.read();
        if (request == null || !request(object(request))) break;
      }
    } catch (JsonParseException | IllegalArgumentException e) {
      throw new IOException("Malformed DAP request", e);
    } finally {
      synchronized (this) {
        cancel();
      }
      if (worker != null) {
        try {
          worker.join();
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
      }
    }
  }

  private static boolean flag(JsonObject args, String key, boolean fallback) {
    if (!args.has(key)) return fallback;
    var value = args.get(key);
    if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean())
      throw new IllegalArgumentException();
    return value.getAsBoolean();
  }

  private static void require(boolean ok, String message) {
    if (!ok) throw new IllegalArgumentException(message);
  }

  private void response(int id, String command, Object body) throws IOException {
    transport.send(
        Map.of(
            "seq",
            ++seq,
            "type",
            "response",
            "request_seq",
            id,
            "command",
            command,
            "success",
            true,
            "body",
            body));
  }

  private void event(String name, Object body) throws IOException {
    transport.send(Map.of("seq", ++seq, "type", "event", "event", name, "body", body));
  }

  // The request thread and the guest serialize state transitions and outgoing sequence numbers.
  private synchronized boolean request(JsonObject request) throws IOException {
    int id = integer(request.get("seq"));
    String command = string(request.get("command"));
    try {
      require("request".equals(string(request.get("type"))), "Expected a DAP request");
      var args = request.has("arguments") ? object(request.get("arguments")) : new JsonObject();
      require(
          phase != Phase.NEW || command.equals("initialize") || command.equals("disconnect"),
          "Initialize the adapter first");
      if (args.has("threadId")) require(integer(args.get("threadId")) == 1, "Unknown thread");
      switch (command) {
        case "initialize" -> {
          require(phase == Phase.NEW, "Already initialized");
          require(
              !args.has("pathFormat") || string(args.get("pathFormat")).equals("path"),
              "Only filesystem paths are supported");
          lineBase = flag(args, "linesStartAt1", true) ? 1 : 0;
          columnBase = flag(args, "columnsStartAt1", true) ? 1 : 0;
          phase = Phase.CONFIGURING;
          response(
              id,
              command,
              Map.of("supportsConfigurationDoneRequest", true, "supportsTerminateRequest", true));
          event("initialized", Map.of());
        }
        case "launch" -> {
          require(phase == Phase.CONFIGURING && program == null, "Only one launch per session");
          var input = Path.of(string(args.get("program")));
          Path base =
              Path.of(System.getenv().getOrDefault("BUILD_WORKING_DIRECTORY", "")).toAbsolutePath();
          Path cwd = args.has("cwd") ? base.resolve(string(args.get("cwd"))).normalize() : null;
          var file = (cwd == null ? base : cwd).resolve(input).normalize();
          String name = file.getFileName() == null ? "" : file.getFileName().toString();
          require(
              name.equals("BUILD")
                  || name.equals("BUILD.bazel")
                  || name.endsWith(".star")
                  || name.endsWith(".bzl"),
              "Expected a .star, .bzl, BUILD or BUILD.bazel program");
          require(Files.isRegularFile(file), "Program must be a regular file");
          require(
              cwd == null || (Files.isDirectory(cwd) && file.startsWith(cwd)),
              "Program must be inside cwd");
          noDebug = flag(args, "noDebug", false);
          typeSyntax = flag(args, "typeSyntax", false);
          stopReason = flag(args, "stopOnEntry", false) ? "entry" : null;
          workspace = cwd == null ? file.getParent() : cwd;
          program = file;
          response(id, command, Map.of());
          startIfReady();
        }
        case "setBreakpoints" -> response(id, command, setBreakpoints(args));
        case "setExceptionBreakpoints" -> {
          require(
              !args.has("filters") || args.getAsJsonArray("filters").isEmpty(),
              "Exception filters are unavailable");
          response(id, command, Map.of("breakpoints", List.of()));
        }
        case "configurationDone" -> {
          require(phase == Phase.CONFIGURING && !configured, "Already configured");
          configured = true;
          response(id, command, Map.of());
          startIfReady();
        }
        case "threads" ->
            response(
                id,
                command,
                Map.of(
                    "threads",
                    phase == Phase.RUNNING || phase == Phase.STOPPED
                        ? List.of(Map.of("id", 1, "name", "Starlark"))
                        : List.of()));
        case "stackTrace" -> {
          require(phase == Phase.STOPPED, "Thread is running");
          response(
              id,
              command,
              Map.of(
                  "stackFrames",
                  slice(stack, args, "startFrame", "levels"),
                  "totalFrames",
                  stack.size()));
        }
        case "scopes" -> {
          int frame = integer(args.get("frameId"));
          require(locals.containsKey(frame), "Unknown or expired frame");
          response(
              id,
              command,
              Map.of(
                  "scopes",
                  List.of(
                      Map.of(
                          "name",
                          "Locals",
                          "presentationHint",
                          "locals",
                          "variablesReference",
                          frame,
                          "expensive",
                          false))));
        }
        case "variables" -> {
          var values = locals.get(integer(args.get("variablesReference")));
          require(values != null, "Unknown or expired variables reference");
          response(id, command, Map.of("variables", slice(values, args, "start", "count")));
        }
        case "pause" -> {
          require(phase == Phase.RUNNING && !noDebug, "No running debug thread");
          stopReason = "pause";
          stopDepth = Integer.MAX_VALUE;
          response(id, command, Map.of());
        }
        case "continue", "stepIn", "next", "stepOut" -> {
          require(phase == Phase.STOPPED, "Thread is not stopped");
          stopReason = command.equals("continue") ? null : "step";
          stopDepth =
              switch (command) {
                case "next" -> stack.size();
                case "stepOut" -> stack.size() - 1;
                default -> Integer.MAX_VALUE;
              };
          stack.clear();
          locals.clear();
          response(
              id,
              command,
              command.equals("continue") ? Map.of("allThreadsContinued", true) : Map.of());
          event("continued", Map.of("threadId", 1, "allThreadsContinued", true));
          phase = Phase.RUNNING;
          notifyAll();
        }
        case "terminate", "disconnect" -> {
          response(id, command, Map.of());
          cancel();
          if (worker == null && phase != Phase.ENDED) {
            phase = Phase.ENDED;
            event("terminated", Map.of());
          }
          return !command.equals("disconnect");
        }
        default -> throw new IllegalArgumentException("Unsupported request: " + command);
      }
    } catch (IllegalArgumentException | IllegalStateException | ClassCastException invalid) {
      transport.send(
          Map.of(
              "seq",
              ++seq,
              "type",
              "response",
              "request_seq",
              id,
              "command",
              command,
              "success",
              false,
              "message",
              invalid.getMessage() == null ? "Invalid arguments" : invalid.getMessage()));
    }
    return true;
  }

  // The initialized event lets clients configure breakpoints concurrently with launch.
  private void startIfReady() throws IOException {
    if (program == null || !configured) return;
    phase = Phase.RUNNING;
    event("thread", Map.of("reason", "started", "threadId", 1));
    worker = Thread.ofPlatform().name("Starlark").start(this::evaluate);
  }

  private static <T> List<T> slice(List<T> values, JsonObject args, String offset, String count) {
    int start = args.has(offset) ? integer(args.get(offset)) : 0;
    int limit = args.has(count) ? integer(args.get(count)) : 0;
    require(start >= 0 && limit >= 0, "Invalid page");
    if (start >= values.size()) return List.of();
    return values.subList(
        start, limit == 0 ? values.size() : start + Math.min(limit, values.size() - start));
  }

  private void cancel() {
    if (phase == Phase.ENDED || phase == Phase.ENDING) return;
    phase = Phase.ENDING;
    stack.clear();
    locals.clear();
    notifyAll();
    if (worker != null) worker.interrupt();
  }

  private static Map<String, Object> source(Path file) {
    return Map.of("name", file.getFileName().toString(), "path", file.toString());
  }

  private Path path(String name) {
    if (!name.startsWith("//")) return program;
    int colon = name.indexOf(':');
    return workspace.resolve(name.substring(2, colon)).resolve(name.substring(colon + 1));
  }

  private Map<String, Object> breakpoint(Path file, int id, int line, boolean verified) {
    return Map.of(
        "id", id, "line", line - 1 + lineBase, "source", source(file), "verified", verified);
  }

  private Object setBreakpoints(JsonObject args) {
    Path file =
        Path.of(string(object(args.get("source")).get("path"))).toAbsolutePath().normalize();
    require(file.getFileName() != null, "Expected a source file");
    var lines = new HashMap<Integer, Integer>();
    var result = new ArrayList<Map<String, Object>>();
    if (args.has("breakpoints")) {
      for (var input : args.getAsJsonArray("breakpoints")) {
        var bp = object(input);
        int line = integer(bp.get("line"));
        require(line >= lineBase && line < Integer.MAX_VALUE, "Invalid source line");
        line += 1 - lineBase;
        require(
            !bp.has("condition") && !bp.has("hitCondition") && !bp.has("logMessage"),
            "Only unconditional breakpoints are supported");
        int id = lines.computeIfAbsent(line, ignored -> nextId++);
        result.add(
            breakpoint(file, id, line, statements.getOrDefault(file, Set.of()).contains(line)));
      }
    }
    breakpoints.put(file, lines);
    return Map.of("breakpoints", result);
  }

  synchronized void loaded(SourceSection section) {
    Path file = path(section.getSource().getName());
    int line = section.getStartLine();
    if (statements.computeIfAbsent(file, ignored -> new HashSet<>()).add(line)) {
      var id = breakpoints.getOrDefault(file, Map.of()).get(line);
      if (id != null) {
        try {
          event(
              "breakpoint",
              Map.of("reason", "changed", "breakpoint", breakpoint(file, id, line, true)));
        } catch (IOException e) {
          cancel();
        }
      }
    }
  }

  synchronized boolean before(SourceSection section) {
    if (phase != Phase.RUNNING) return false;
    Path file = path(section.getSource().getName());
    var hit = breakpoints.getOrDefault(file, Map.of()).get(section.getStartLine());
    if (hit == null
        && (stopReason == null
            || (stopDepth != Integer.MAX_VALUE && DebugInstrument.depth() > stopDepth)))
      return true;
    var frames = DebugInstrument.snapshot(section);
    for (var frame : frames) {
      int id = nextId++;
      var at = frame.location();
      Path framePath = path(at.getSource().getName());
      String name =
          frame.name().equals(at.getSource().getName())
              ? framePath.getFileName().toString()
              : frame.name();
      stack.add(
          Map.of(
              "id",
              id,
              "name",
              name,
              "source",
              source(framePath),
              "line",
              at.getStartLine() - 1 + lineBase,
              "column",
              at.getStartColumn() - 1 + columnBase));
      locals.put(id, frame.locals());
    }
    phase = Phase.STOPPED;
    var body = new HashMap<String, Object>();
    body.put("threadId", 1);
    body.put("allThreadsStopped", true);
    body.put("reason", hit != null ? "breakpoint" : stopReason);
    if (hit != null) body.put("hitBreakpointIds", List.of(hit));
    try {
      event("stopped", body);
      while (phase == Phase.STOPPED) wait();
    } catch (IOException | InterruptedException e) {
      cancel();
    }
    return phase == Phase.RUNNING;
  }

  private void evaluate() {
    String error = null;
    // The guest flushes each print after writing the complete UTF-8 line. Keep the
    // adapter's stdout exclusively for framed DAP messages, including in noDebug mode.
    var output =
        new ByteArrayOutputStream() {
          @Override
          public void flush() throws IOException {
            if (size() == 0) return;
            String text = toString(StandardCharsets.UTF_8);
            reset();
            synchronized (DebugAdapter.this) {
              event("output", Map.of("category", "stdout", "output", text));
            }
          }
        };
    try (var context = StarlarkEngine.standalone(typeSyntax).out(output).build()) {
      if (!noDebug) {
        var instrument = context.getEngine().getInstruments().get(DebugInstrument.ID);
        instrument.lookup(DebugInstrument.class).observe(this);
      }
      String name = program.getFileName().toString();
      // A .bzl in a package subdirectory still resolves :labels from the package root.
      for (var directory = program.getParent();
          directory != null && directory.startsWith(workspace);
          directory = directory.getParent()) {
        if (!Files.isRegularFile(directory.resolve("BUILD"))
            && !Files.isRegularFile(directory.resolve("BUILD.bazel"))) continue;
        String pkg =
            workspace.relativize(directory).toString().replace(java.io.File.separatorChar, '/');
        var host = new PackageHost(workspace, pkg);
        name =
            "//"
                + pkg
                + ":"
                + directory.relativize(program).toString().replace(java.io.File.separatorChar, '/');
        context.initialize("starlark");
        context.enter();
        try {
          StarLanguage.MODULES.get(null).host = host;
        } finally {
          context.leave();
        }
        break;
      }
      var source =
          Source.newBuilder("starlark", Files.readString(program), name)
              .uri(program.toUri())
              .cached(false)
              .buildLiteral();
      context.eval(source);
    } catch (PolyglotException failure) {
      var at = failure.getSourceLocation();
      String prefix =
          at == null
              ? ""
              : path(at.getSource().getName())
                  + ":"
                  + at.getStartLine()
                  + ":"
                  + at.getStartColumn()
                  + ": ";
      error = prefix + failure.getMessage();
    } catch (IOException | RuntimeException e) {
      error = e.toString();
    } finally {
      synchronized (this) {
        int exitCode = phase == Phase.ENDING ? 130 : error == null ? 0 : 1;
        phase = Phase.ENDED;
        try {
          if (exitCode == 1) event("output", Map.of("category", "stderr", "output", error + "\n"));
          event("thread", Map.of("threadId", 1, "reason", "exited"));
          event("exited", Map.of("exitCode", exitCode));
          event("terminated", Map.of());
        } catch (IOException e) {
          throw new UncheckedIOException(e);
        }
      }
    }
  }
}
