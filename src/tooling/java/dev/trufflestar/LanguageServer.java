package dev.trufflestar;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.Strictness;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ProtocolException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Single-threaded LSP 3.17 server. Document URIs are opaque keys supplied by the editor. */
public final class LanguageServer {
  private static final Gson JSON =
      new GsonBuilder()
          .setStrictness(Strictness.STRICT)
          .serializeNulls()
          .disableHtmlEscaping()
          .create();
  private static final int MAX_FRAME = 8 * 1024 * 1024;
  private static final int MAX_TEXT = 1024 * 1024;
  private static final int MAX_DOCUMENTS = 64;

  private enum State {
    NEW,
    RUNNING,
    SHUTDOWN
  }

  private record Snapshot(int version, EditorDocument document) {}

  private final Map<String, Snapshot> documents = new HashMap<>();
  private final InputStream input;
  private final OutputStream output;
  private final byte[] header = new byte[8192];
  private State state = State.NEW;

  LanguageServer(InputStream input, OutputStream output) {
    this.input = new BufferedInputStream(input);
    this.output = output;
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
      byte[] body;
      try {
        body = readFrame();
      } catch (ProtocolException malformed) {
        // The next frame boundary is unknown. Never try to interpret a body as headers.
        error(null, -32700, "Invalid LSP frame");
        return 1;
      }
      if (body == null) break;
      JsonElement message;
      try {
        String json = UTF_8.newDecoder().decode(ByteBuffer.wrap(body)).toString();
        message = JSON.fromJson(json, JsonElement.class);
        if (message == null) throw new JsonParseException("Empty message");
      } catch (CharacterCodingException | JsonParseException malformed) {
        error(null, -32700, "Parse error");
        continue;
      }
      if (!handle(message)) break;
    }
    return state == State.SHUTDOWN ? 0 : 1;
  }

  private byte[] readFrame() throws IOException {
    int size = 0;
    while (true) {
      if (size == header.length) throw new ProtocolException();
      int b = input.read();
      if (b == -1 && size == 0) return null;
      if (b < 0 || b > 127) throw new ProtocolException();
      header[size++] = (byte) b;
      if (size >= 4
          && b == '\n'
          && header[size - 2] == '\r'
          && header[size - 3] == '\n'
          && header[size - 4] == '\r') break;
    }
    int length = -1;
    for (String field : new String(header, 0, size - 4, US_ASCII).split("\r\n")) {
      int colon = field.indexOf(':');
      if (colon < 1 || field.indexOf('\n') >= 0 || field.indexOf('\r') >= 0) {
        throw new ProtocolException();
      }
      String name = field.substring(0, colon);
      String value = field.substring(colon + 1).trim();
      if (name.equalsIgnoreCase("Content-Length")) {
        if (length != -1 || !value.matches("[0-9]{1,9}")) throw new ProtocolException();
        length = Integer.parseInt(value);
      } else if (name.equalsIgnoreCase("Content-Type")) {
        for (String parameter : value.split(";")) {
          String[] pair = parameter.split("=", 2);
          if (pair[0].trim().equalsIgnoreCase("charset")
              && (pair.length != 2 || !pair[1].trim().matches("(?i)(utf-?8|\"utf-?8\")"))) {
            throw new ProtocolException();
          }
        }
      }
    }
    if (length < 0 || length > MAX_FRAME) throw new ProtocolException();
    byte[] body = input.readNBytes(length);
    if (body.length != length) throw new ProtocolException();
    return body;
  }

  private void send(Object message) throws IOException {
    byte[] bytes = JSON.toJson(message).getBytes(UTF_8);
    output.write(("Content-Length: " + bytes.length + "\r\n\r\n").getBytes(US_ASCII));
    output.write(bytes);
    output.flush();
  }

  private void reply(JsonElement id, String key, Object value) throws IOException {
    var message = new HashMap<String, Object>();
    message.put("jsonrpc", "2.0");
    message.put("id", id);
    message.put(key, value);
    send(message);
  }

  private void error(JsonElement id, int code, String message) throws IOException {
    reply(id, "error", Map.of("code", code, "message", message));
  }

  private static JsonObject object(JsonElement value) {
    if (value == null || !value.isJsonObject()) throw new IllegalArgumentException();
    return value.getAsJsonObject();
  }

  private static String string(JsonElement value) {
    if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
      throw new IllegalArgumentException();
    }
    return value.getAsString();
  }

  private static int integer(JsonElement value) {
    if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
      throw new IllegalArgumentException();
    }
    return Integer.parseInt(value.getAsString());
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
      send(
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
    send(Map.of("jsonrpc", "2.0", "method", "textDocument/publishDiagnostics", "params", params));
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
