package net.starlark.java.eval;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.google.devtools.build.lib.unsafe.StringUnsafe;
import dev.elide.truffledata.json.JsonLimits;
import dev.elide.truffledata.json.JsonMessage;
import dev.elide.truffledata.tape.TapeSink;
import dev.elide.truffledata.tape.TapeText;
import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.logging.Logger;

/** Export a validated TruffleData tape directly into caller-owned Starlark containers. */
public final class JsonBackend implements TapeSink {
  private static final boolean ENABLED =
      Boolean.parseBoolean(System.getProperty("trufflestar.json", "true"));
  private static final AtomicBoolean TRACE =
      new AtomicBoolean(Boolean.getBoolean("trufflestar.rpc.trace"));

  /** Java null requests Bazel's original decoder. JSON null is Starlark.NONE. */
  public static Object decode(
      String input, Mutability mu, boolean byteStrings, Function<byte[], JsonMessage> parse) {
    if (!ENABLED || input.length() > JsonLimits.DEFAULT.maxInputBytes() || mu.isFrozen()) {
      return null;
    }
    byte[] utf8;
    if (byteStrings || StringUnsafe.isAscii(input)) {
      // The native parser copies the input. Bazel already stores its raw bytes in a String.
      if (StringUnsafe.getCoder(input) != StringUnsafe.LATIN1) {
        return null;
      }
      utf8 = StringUnsafe.getInternalStringBytes(input);
    } else {
      // getBytes silently replaces unpaired surrogates, which Bazel keeps in literal text.
      if (StringUnsafe.getCoder(input) != StringUnsafe.LATIN1
          && !UTF_8.newEncoder().canEncode(input)) {
        return null;
      }
      utf8 = input.getBytes(UTF_8);
    }

    JsonMessage message;
    try {
      message = parse.apply(utf8);
    } catch (IllegalArgumentException rejected) {
      // Duplicates, malformed input and parser limits need Bazel's own semantics and offsets.
      return null;
    }
    try (message) {
      var sink = new JsonBackend(mu, byteStrings);
      message.export(sink);
      if (sink.needsSpelling) {
        return null;
      }
      if (TRACE.get() && TRACE.getAndSet(false)) {
        Logger.getLogger("trufflestar.rpc").info("TruffleData decoded JSON");
      }
      return sink.result;
    }
  }

  private final Mutability mu;
  private final boolean byteStrings;
  private Object result;
  private boolean needsSpelling;
  private Frame current;

  private JsonBackend(Mutability mu, boolean byteStrings) {
    this.mu = mu;
    this.byteStrings = byteStrings;
  }

  // Records in an array often have the same keys in order. Cache a bounded
  // prefix per nesting level for this document only. Never retain a TapeText.
  private record Key(byte[] bytes, String value) {}

  // Reuse the stack across siblings. Only the released list or dictionary owns its storage.
  private static final class Frame {
    final Frame parent;
    Frame child;
    LinkedHashMap<String, Object> object;
    String key;
    Key[] keys;
    Object[] array;
    int index;

    Frame(Frame parent) {
      this.parent = parent;
    }
  }

  private Frame push() {
    if (current == null) {
      current = new Frame(null);
    } else {
      if (current.child == null) current.child = new Frame(current);
      current = current.child;
    }
    return current;
  }

  @Override
  public void beginObject(long members) {
    push().object = LinkedHashMap.newLinkedHashMap(Math.toIntExact(members));
  }

  @Override
  public void beginArray(long elements) {
    push().array = new Object[Math.toIntExact(elements)];
  }

  @Override
  public void end() {
    Frame finished = current;
    current = finished.parent;
    if (finished.object != null) {
      add(Dict.wrap(mu, finished.object));
      finished.object = null;
      finished.key = null;
    } else {
      add(StarlarkList.wrap(mu, finished.array));
      finished.array = null;
    }
    finished.index = 0;
  }

  private void add(Object value) {
    if (current == null) {
      result = value;
    } else if (current.object != null) {
      current.object.put(current.key, value);
    } else {
      current.array[current.index++] = value;
    }
  }

  private String text(TapeText text) {
    if (!byteStrings || text.isAscii()) return text.toJavaString();
    // The cursor expires after the event. Transfer one fresh copy to Bazel's byte string.
    byte[] bytes = new byte[text.utf8Length()];
    text.copyUtf8(bytes, 0);
    return StringUnsafe.newInstance(bytes, StringUnsafe.LATIN1);
  }

  @Override
  public void key(TapeText text) {
    int slot = current.index++;
    if (current.parent == null || slot >= 16 || text.utf8Length() > 128) {
      current.key = text(text);
      return;
    }
    if (current.keys == null) current.keys = new Key[16];
    Key cached = current.keys[slot];
    if (cached == null || !text.utf8Equals(cached.bytes())) {
      byte[] bytes = new byte[text.utf8Length()];
      text.copyUtf8(bytes, 0);
      String value =
          byteStrings
              ? StringUnsafe.newInstance(bytes, StringUnsafe.LATIN1)
              : new String(bytes, UTF_8);
      current.keys[slot] = cached = new Key(bytes, value);
    }
    current.key = cached.value();
  }

  @Override
  public void stringValue(TapeText text) {
    add(text(text));
  }

  @Override
  public void nullValue() {
    add(Starlark.NONE);
  }

  @Override
  public void booleanValue(boolean value) {
    add(value);
  }

  @Override
  public void longValue(long value) {
    add(StarlarkInt.of(value));
  }

  @Override
  public void unsignedValue(long bits) {
    add(StarlarkInt.of(BigInteger.valueOf(bits & Long.MAX_VALUE).setBit(63)));
  }

  @Override
  public void doubleValue(double value) {
    // The tape reports integer -0 and floating -0.0 (including underflow) identically.
    // Only the original token can tell Bazel which type to return.
    if (Double.doubleToRawLongBits(value) == Long.MIN_VALUE) needsSpelling = true;
    add(StarlarkFloat.of(value));
  }

  @Override
  public void decimalValue(TapeText text) {
    String token = text.toJavaString();
    add(
        token.indexOf('.') >= 0 || token.indexOf('e') >= 0 || token.indexOf('E') >= 0
            ? StarlarkFloat.of(Double.parseDouble(token))
            : StarlarkInt.parse(token, 10));
  }
}
