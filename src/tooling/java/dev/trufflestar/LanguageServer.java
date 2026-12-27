package dev.trufflestar;

import static dev.trufflestar.FramedJson.integer;
import static dev.trufflestar.FramedJson.object;
import static dev.trufflestar.FramedJson.string;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ProtocolException;
import java.nio.charset.CharacterCodingException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Single-threaded LSP 3.17 server. Document URIs are opaque keys supplied by the editor. */
public final class LanguageServer {
  private static final int MAX_TEXT = 1024 * 1024;
  private static final int MAX_DOCUMENTS = 64;

  private enum State {
    NEW,
    RUNNING,
    SHUTDOWN
  }

  private record Snapshot(int version, EditorDocument document) {}

  private final Map<String, Snapshot> documents = new HashMap<>();
  private final FramedJson transport;
  private State state = State.NEW;

  LanguageServer(InputStream input, OutputStream output) {
    transport = new FramedJson(input, output);
  }

  public static void main(String[] args) throws IOException {
    if (args.length > 1 || (args.length == 1 && !args[0].equals("--stdio"))) {
      System.err.println("Usage: trufflestar_lsp [--stdio]");
      System.exit(2);
    }
    System.exit(new LanguageServer(System.in, System.out).run());
  }

  int run() throws IOException {
    while (true) {
      JsonElement message;
      try {
        message = transport.read();
        if (message == null) break;
      } catch (ProtocolException malformed) {
        // The next frame boundary is unknown. Never try to interpret a body as headers.
        error(null, -32700, "Invalid LSP frame");
        return 1;
      } catch (CharacterCodingException | JsonParseException malformed) {
        error(null, -32700, "Parse error");
        continue;
      }
      if (!handle(message)) break;
    }
    return state == State.SHUTDOWN ? 0 : 1;
  }

  private void reply(JsonElement id, String key, Object value) throws IOException {
    var message = new HashMap<String, Object>();
    message.put("jsonrpc", "2.0");
    message.put("id", id);
    message.put(key, value);
    transport.send(message);
  }

  private void error(JsonElement id, int code, String message) throws IOException {
    reply(id, "error", Map.of("code", code, "message", message));
  }

  private boolean handle(JsonElement message) throws IOException {
    JsonObject request;
    JsonElement id;
    String method;
    try {
      request = object(message);
      id = request.get("id");
      if (id != null && !(id.isJsonPrimitive() && id.getAsJsonPrimitive().isString())) integer(id);
      if (!string(request.get("jsonrpc")).equals("2.0")) throw new IllegalArgumentException();
      method = string(request.get("method"));
    } catch (IllegalArgumentException invalid) {
      error(null, -32600, "Invalid Request");
      return true;
    }
    if (id == null && method.equals("exit")) return false;
    if (state == State.NEW && !method.equals("initialize")) {
      if (id != null) error(id, -32002, "Server not initialized");
    } else if (state == State.SHUTDOWN || (state == State.RUNNING && method.equals("initialize"))) {
      if (id != null) error(id, -32600, "Invalid lifecycle request");
    } else {
      try {
        if (id == null) {
          notification(method, request.get("params"));
        } else {
          switch (method) {
            case "initialize" -> {
              state = State.RUNNING;
              reply(id, "result", capabilities());
            }
            case "shutdown" -> {
              documents.clear();
              state = State.SHUTDOWN;
              reply(id, "result", null);
            }
            case "textDocument/completion",
                "textDocument/documentSymbol",
                "textDocument/definition",
                "textDocument/hover" ->
                reply(id, "result", query(method, object(request.get("params"))));
            default -> error(id, -32601, "Method not found");
          }
        }
      } catch (IllegalArgumentException invalid) {
        if (id != null) error(id, -32602, "Invalid params");
      } catch (RuntimeException | StackOverflowError failed) {
        if (id != null) error(id, -32603, "Document analysis failed");
      }
    }
    return true;
  }

  private static Map<String, Object> capabilities() {
    return Map.of(
        "serverInfo", Map.of("name", "TruffleStar"),
        "capabilities",
            Map.of(
                "positionEncoding",
                "utf-16",
                "textDocumentSync",
                Map.of("openClose", true, "change", 1),
                "completionProvider",
                Map.of(),
                "documentSymbolProvider",
                true,
                "definitionProvider",
                true,
                "hoverProvider",
                true));
  }

  private void notification(String method, JsonElement params) throws IOException {
    if (!method.equals("textDocument/didOpen")
        && !method.equals("textDocument/didChange")
        && !method.equals("textDocument/didClose")) return;
    JsonObject p = object(params);
    JsonObject doc = object(p.get("textDocument"));
    String uri = string(doc.get("uri"));
    if (uri.isEmpty() || uri.length() > 8192) throw new IllegalArgumentException();
    if (method.equals("textDocument/didClose")) {
      if (documents.remove(uri) != null) publish(Map.of("uri", uri, "diagnostics", List.of()));
      return;
    }
    int version = integer(doc.get("version"));
    Snapshot previous = documents.get(uri);
    String text;
    if (method.equals("textDocument/didChange")) {
      if (previous == null || version <= previous.version()) return;
      JsonElement changes = p.get("contentChanges");
      if (changes == null || !changes.isJsonArray() || changes.getAsJsonArray().isEmpty()) return;
      text = "";
      for (JsonElement edit : changes.getAsJsonArray()) {
        JsonObject change = object(edit);
        if (change.has("range") || change.has("rangeLength")) return;
        text = string(change.get("text"));
      }
    } else {
      text = string(doc.get("text"));
    }
    if (previous == null && documents.size() >= MAX_DOCUMENTS) {
      transport.send(
          Map.of(
              "jsonrpc",
              "2.0",
              "method",
              "window/logMessage",
              "params",
              Map.of("type", 1, "message", "TruffleStar document limit exceeded")));
      return;
    }
    EditorDocument document = null;
    List<Map<String, Object>> diagnostics;
    if (text.length() > MAX_TEXT) {
      diagnostics = problem("Document exceeds the limit of 1,048,576 UTF-16 code units");
    } else {
      try {
        document = new EditorDocument(uri, text);
        diagnostics = document.diagnostics();
      } catch (RuntimeException | StackOverflowError failed) {
        diagnostics = problem("Document analysis failed");
      }
    }
    // Keep the version even if analysis failed. The next full change can recover this buffer.
    documents.put(uri, new Snapshot(version, document));
    publish(Map.of("uri", uri, "version", version, "diagnostics", diagnostics));
  }

  private static List<Map<String, Object>> problem(String message) {
    var start = Map.of("line", 0, "character", 0);
    return List.of(
        Map.of(
            "range",
            Map.of("start", start, "end", start),
            "source",
            "trufflestar",
            "severity",
            1,
            "message",
            message));
  }

  private void publish(Map<String, Object> params) throws IOException {
    transport.send(
        Map.of("jsonrpc", "2.0", "method", "textDocument/publishDiagnostics", "params", params));
  }

  private Object query(String method, JsonObject params) {
    String uri = string(object(params.get("textDocument")).get("uri"));
    Snapshot current = documents.get(uri);
    if (current == null || current.document() == null) throw new IllegalArgumentException();
    EditorDocument document = current.document();
    if (method.equals("textDocument/documentSymbol")) return document.symbols();
    JsonObject position = object(params.get("position"));
    int line = integer(position.get("line"));
    int character = integer(position.get("character"));
    if (line < 0 || character < 0) throw new IllegalArgumentException();
    return switch (method) {
      case "textDocument/completion" -> document.completions(line, character);
      case "textDocument/definition" -> document.definition(line, character);
      case "textDocument/hover" -> document.hover(line, character);
      default -> throw new AssertionError(method);
    };
  }
}
