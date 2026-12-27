package dev.trufflestar;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;

public final class LanguageServerTest {
  private static final String URI = "untitled:🌟.bzl";
  private static final Gson JSON = new Gson();
  private final ByteArrayOutputStream input = new ByteArrayOutputStream();

  private void frame(byte[] body) {
    input.writeBytes(
        ("Content-Type: application/vscode-jsonrpc; charset=utf-8\r\n"
                + "content-length: "
                + body.length
                + "\r\n\r\n")
            .getBytes(US_ASCII));
    input.writeBytes(body);
  }

  private void send(Object id, String method, Object params) {
    var message = new HashMap<String, Object>();
    message.put("jsonrpc", "2.0");
    if (id != null) message.put("id", id);
    message.put("method", method);
    if (params != null) message.put("params", params);
    frame(JSON.toJson(message).getBytes(UTF_8));
  }

  private void start() {
    send("init🌟", "initialize", Map.of("capabilities", Map.of()));
    send(null, "initialized", Map.of());
  }

  private void open(String source) {
    send(
        null,
        "textDocument/didOpen",
        Map.of(
            "textDocument",
            Map.of("uri", URI, "version", 1, "languageId", "starlark", "text", source)));
  }

  private void change(int version, String source) {
    send(
        null,
        "textDocument/didChange",
        Map.of(
            "textDocument",
            Map.of("uri", URI, "version", version),
            "contentChanges",
            List.of(Map.of("text", source))));
  }

  private void query(int id, String method, int line, int character) {
    send(
        id,
        "textDocument/" + method,
        Map.of(
            "textDocument",
            Map.of("uri", URI),
            "position",
            Map.of("line", line, "character", character)));
  }

  private List<JsonObject> finish() throws IOException {
    send(100, "shutdown", null);
    send(null, "exit", null);
    var responses = run(0);
    JsonObject shutdown = responses.removeLast();
    assertEquals(100, shutdown.get("id").getAsInt());
    assertTrue(shutdown.get("result").isJsonNull());
    return responses;
  }

  private List<JsonObject> run(int status) throws IOException {
    var output = new ByteArrayOutputStream();
    var server = new LanguageServer(new ByteArrayInputStream(input.toByteArray()), output);
    assertEquals(status, server.run());
    var responses = new ArrayList<JsonObject>();
    var stream = new ByteArrayInputStream(output.toByteArray());
    while (stream.available() != 0) {
      StringBuilder header = new StringBuilder();
      int next;
      while ((next = stream.read()) != '\r') {
        assertTrue("Unexpected stdout", next >= 0 && header.length() < 32);
        header.append((char) next);
      }
      assertTrue(header.toString().startsWith("Content-Length: "));
      int size = Integer.parseInt(header.substring("Content-Length: ".length()));
      assertEquals("\n\r\n", new String(stream.readNBytes(3), US_ASCII));
      byte[] body = stream.readNBytes(size);
      assertEquals(size, body.length);
      String json = UTF_8.newDecoder().decode(ByteBuffer.wrap(body)).toString();
      JsonObject response = JsonParser.parseString(json).getAsJsonObject();
      assertEquals("2.0", response.get("jsonrpc").getAsString());
      responses.add(response);
    }
    return responses;
  }

  private static int code(JsonObject response) {
    return response.getAsJsonObject("error").get("code").getAsInt();
  }

  @Test
  public void lifecycleAndRequestErrors() throws IOException {
    send(null, "initialized", Map.of());
    query(0, "hover", 0, 0);
    start();
    send(2, "initialize", Map.of());
    send(null, "unknown", null);
    send(3, "unknown", null);
    send(4, "textDocument/completion", Map.of());
    send(5, "shutdown", null);
    send(6, "unknown", null);
    send(null, "exit", null);
    send(7, "unknown", null);
    var replies = run(0);
    assertEquals(7, replies.size());
    assertEquals(-32002, code(replies.get(0)));
    assertEquals("init🌟", replies.get(1).get("id").getAsString());
    var caps = replies.get(1).getAsJsonObject("result").getAsJsonObject("capabilities");
    assertEquals("utf-16", caps.get("positionEncoding").getAsString());
    assertEquals(1, caps.getAsJsonObject("textDocumentSync").get("change").getAsInt());
    assertEquals(-32600, code(replies.get(2)));
    assertEquals(-32601, code(replies.get(3)));
    assertEquals(-32602, code(replies.get(4)));
    assertTrue(replies.get(5).get("result").isJsonNull());
    assertEquals(-32600, code(replies.get(6)));
  }

  @Test
  public void exitBeforeShutdownFailsWithoutReply() throws IOException {
    send(null, "exit", null);
    assertTrue(run(1).isEmpty());
  }

  @Test
  public void fullSyncRoutesQueriesAndClearsDiagnostics() throws IOException {
    start();
    open("def greet(name):\n    return name\n\ngreet('you')\n");
    query(1, "definition", 3, 2);
    query(2, "hover", 3, 2);
    query(3, "completion", 3, 2);
    query(4, "documentSymbol", 0, 0);
    query(5, "definition", 2, 0);
    change(3, "x = (");
    change(2, "stale = 1");
    change(4, "load(':absent.bzl', 'f')\nfail('never executed')\n");
    send(null, "textDocument/didClose", Map.of("textDocument", Map.of("uri", URI)));
    query(6, "documentSymbol", 0, 0);
    var replies = finish();
    assertEquals(11, replies.size());
    var opened = replies.get(1);
    assertEquals("textDocument/publishDiagnostics", opened.get("method").getAsString());
    assertEquals(URI, opened.getAsJsonObject("params").get("uri").getAsString());
    assertTrue(opened.getAsJsonObject("params").getAsJsonArray("diagnostics").isEmpty());
    var definition = replies.get(2).getAsJsonObject("result");
    assertEquals(URI, definition.get("uri").getAsString());
    assertEquals(
        4,
        definition.getAsJsonObject("range").getAsJsonObject("start").get("character").getAsInt());
    assertEquals(
        "def greet(name)",
        replies
            .get(3)
            .getAsJsonObject("result")
            .getAsJsonObject("contents")
            .get("value")
            .getAsString());
    assertEquals(
        "greet",
        replies
            .get(4)
            .getAsJsonArray("result")
            .get(0)
            .getAsJsonObject()
            .get("label")
            .getAsString());
    assertEquals(
        "greet",
        replies.get(5).getAsJsonArray("result").get(0).getAsJsonObject().get("name").getAsString());
    assertTrue(replies.get(6).get("result").isJsonNull());
    assertEquals(3, replies.get(7).getAsJsonObject("params").get("version").getAsInt());
    assertFalse(replies.get(7).getAsJsonObject("params").getAsJsonArray("diagnostics").isEmpty());
    assertTrue(replies.get(8).getAsJsonObject("params").getAsJsonArray("diagnostics").isEmpty());
    assertTrue(replies.get(9).getAsJsonObject("params").getAsJsonArray("diagnostics").isEmpty());
    assertEquals(-32602, code(replies.get(10)));
  }

  @Test
  public void oversizedEditDropsOldAnalysisAndRecovers() throws IOException {
    start();
    open("before = 1");
    change(2, "x".repeat(1_048_577));
    query(1, "documentSymbol", 0, 0);
    change(3, "after = 1");
    query(2, "documentSymbol", 0, 0);
    var replies = finish();
    assertEquals(6, replies.size());
    assertFalse(replies.get(2).getAsJsonObject("params").getAsJsonArray("diagnostics").isEmpty());
    assertEquals(-32602, code(replies.get(3)));
    assertEquals(
        "after",
        replies.get(5).getAsJsonArray("result").get(0).getAsJsonObject().get("name").getAsString());
  }

  @Test
  public void closingADocumentReleasesItsSlot() throws IOException {
    start();
    for (int i = 0; i < 64; i++) {
      send(
          null,
          "textDocument/didOpen",
          Map.of("textDocument", Map.of("uri", "untitled:" + i, "version", 1, "text", "")));
    }
    open("overflow = 1");
    send(null, "textDocument/didClose", Map.of("textDocument", Map.of("uri", "untitled:0")));
    open("admitted = 1");
    var replies = finish();
    assertEquals(68, replies.size());
    assertEquals("window/logMessage", replies.get(65).get("method").getAsString());
    assertEquals(URI, replies.getLast().getAsJsonObject("params").get("uri").getAsString());
  }

  @Test
  public void invalidBodiesRecoverAtTheNextFrame() throws IOException {
    frame(new byte[] {(byte) 0xc3, 0x28});
    frame("{'method':'initialize'}".getBytes(US_ASCII));
    frame("[]".getBytes(US_ASCII));
    send(true, "unknown", null);
    start();
    var replies = finish();
    assertEquals(5, replies.size());
    assertEquals(-32700, code(replies.get(0)));
    assertEquals(-32700, code(replies.get(1)));
    assertEquals(-32600, code(replies.get(2)));
    assertEquals(-32600, code(replies.get(3)));
    assertTrue(replies.get(3).get("id").isJsonNull());
  }

  @Test
  public void impossibleBoundariesStopWithoutReadingAnotherRequest() throws IOException {
    for (String invalid :
        List.of(
            "Content-Length: 1\r\nContent-Length: 2\r\n\r\n{}",
            "Content-Length: 2\r\n"
                + "Content-Type: application/vscode-jsonrpc; charset=ascii\r\n\r\n"
                + "{}",
            "Other: 1\r\n\r\n",
            "Content-Length: -1\r\n\r\n",
            "Content-Length: 8388609\r\n\r\n",
            "Content-Length: 2\r\n\r\n{",
            "X".repeat(8193))) {
      input.reset();
      input.writeBytes(invalid.getBytes(US_ASCII));
      var replies = run(1);
      assertEquals(1, replies.size());
      assertEquals(-32700, code(replies.getFirst()));
    }
  }
}
