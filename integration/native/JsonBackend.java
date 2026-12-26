package net.starlark.java.lib.json;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.google.devtools.build.lib.unsafe.StringUnsafe;
import com.google.devtools.build.lib.util.StringEncoding;
import dev.elide.truffledata.json.JsonLimits;
import dev.elide.truffledata.json.JsonMessage;
import dev.elide.truffledata.tape.TapeValue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.logging.Logger;
import net.starlark.java.eval.Dict;
import net.starlark.java.eval.EvalException;
import net.starlark.java.eval.Mutability;
import net.starlark.java.eval.Starlark;
import net.starlark.java.eval.StarlarkFloat;
import net.starlark.java.eval.StarlarkInt;
import net.starlark.java.eval.StarlarkList;

/** Materialize a validated TruffleData tape while it still owns the input. */
final class JsonBackend {
  // json_backend.py initializes these once per server, after startup options are available.
  private static final boolean ENABLED =
      Boolean.parseBoolean(System.getProperty("trufflestar.json", "true"));
  private static final AtomicBoolean TRACE =
      new AtomicBoolean(Boolean.getBoolean("trufflestar.rpc.trace"));

  /** Java null requests Bazel's original decoder. JSON null is Starlark.NONE. */
  static Object decode(
      String input, Mutability mu, boolean byteStrings, Function<byte[], JsonMessage> parse)
      throws EvalException {
    if (!ENABLED || input.length() > JsonLimits.DEFAULT.maxInputBytes()) {
      return null;
    }
    byte[] utf8;
    if (byteStrings) {
      // The native parser copies the input. Bazel already stores its raw bytes in a String.
      if (StringUnsafe.getCoder(input) != StringUnsafe.LATIN1) {
        return null;
      }
      utf8 = StringUnsafe.getInternalStringBytes(input);
    } else {
      // getBytes silently replaces unpaired surrogates, which Bazel keeps in literal text.
      if (!UTF_8.newEncoder().canEncode(input)) {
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
      Object result = materialize(message.root(), mu, byteStrings);
      if (TRACE.get() && TRACE.getAndSet(false)) {
        Logger.getLogger("trufflestar.rpc").info("TruffleData decoded JSON");
      }
      return result;
    }
  }

  private static Object materialize(TapeValue value, Mutability mu, boolean byteStrings)
      throws EvalException {
    return switch (value.kind()) {
      case NULL -> Starlark.NONE;
      case BOOLEAN -> value.booleanValue();
      case STRING -> text(value, byteStrings);
      case NUMBER -> {
        // The spelling distinguishes integer -0 from floating -0.0 and preserves unbounded ints.
        String token = value.numberText();
        yield token.indexOf('.') >= 0 || token.indexOf('e') >= 0 || token.indexOf('E') >= 0
            ? StarlarkFloat.of(Double.parseDouble(token))
            : StarlarkInt.parse(token, 10);
      }
      case ARRAY -> {
        StarlarkList<Object> list = StarlarkList.newList(mu);
        for (var element : value.elements()) {
          list.addElement(materialize(element, mu, byteStrings));
        }
        yield list;
      }
      case OBJECT -> {
        Dict<String, Object> dict = Dict.of(mu);
        for (var member : value.members()) {
          dict.putEntry(
              text(member.getKey(), byteStrings), materialize(member.getValue(), mu, byteStrings));
        }
        yield dict;
      }
    };
  }

  private static String text(TapeValue value, boolean byteStrings) {
    String text = value.stringValue();
    return byteStrings ? StringEncoding.unicodeToInternal(text) : text;
  }

  private JsonBackend() {}
}
