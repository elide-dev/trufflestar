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

/** Bounded UTF-8 JSON messages shared by the two stdio editor protocols. */
final class FramedJson {
  private static final Gson JSON =
      new GsonBuilder()
          .setStrictness(Strictness.STRICT)
          .serializeNulls()
          .disableHtmlEscaping()
          .create();
  private static final int MAX_FRAME = 8 * 1024 * 1024;
  private final InputStream input;
  private final OutputStream output;
  private final byte[] header = new byte[8192];

  FramedJson(InputStream input, OutputStream output) {
    this.input = new BufferedInputStream(input);
    this.output = output;
  }

  JsonElement read() throws IOException {
    byte[] body = readFrame();
    if (body == null) return null;
    String json = UTF_8.newDecoder().decode(ByteBuffer.wrap(body)).toString();
    var message = JSON.fromJson(json, JsonElement.class);
    if (message == null) throw new JsonParseException("Empty message");
    return message;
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

  synchronized void send(Object message) throws IOException {
    byte[] bytes = JSON.toJson(message).getBytes(UTF_8);
    output.write(("Content-Length: " + bytes.length + "\r\n\r\n").getBytes(US_ASCII));
    output.write(bytes);
    output.flush();
  }

  static JsonObject object(JsonElement value) {
    if (value == null || !value.isJsonObject()) throw new IllegalArgumentException();
    return value.getAsJsonObject();
  }

  static String string(JsonElement value) {
    if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
      throw new IllegalArgumentException();
    }
    return value.getAsString();
  }

  static int integer(JsonElement value) {
    if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
      throw new IllegalArgumentException();
    }
    return Integer.parseInt(value.getAsString());
  }
}
