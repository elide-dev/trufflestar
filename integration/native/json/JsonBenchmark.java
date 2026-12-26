package net.starlark.java.lib.json;

import static java.nio.charset.StandardCharsets.UTF_8;

import dev.elide.truffledata.json.JsonSvm;
import java.util.List;
import java.util.Map;
import net.starlark.java.eval.Mutability;
import net.starlark.java.eval.Starlark;
import net.starlark.java.eval.StarlarkSemantics;
import net.starlark.java.eval.StarlarkThread;

/** Run the same manifest through the packaged JSON code without starting a Bazel server. */
public final class JsonBenchmark {
  private static String manifest() {
    var out = new StringBuilder("{\"dependencies\":[");
    for (int i = 0; i < 2000; i++) {
      if (i > 0) out.append(',');
      out.append("{\"module\":\"lib")
          .append(i)
          .append("\",\"version\":")
          .append(i)
          .append(",\"artifacts\":[\"lib.jar\",\"lib-sources.jar\"],\"active\":true}");
    }
    return out.append("]}").toString();
  }

  private static void check(Object value) {
    var modules = (List<?>) ((Map<?, ?>) value).get("dependencies");
    var last = (Map<?, ?>) modules.getLast();
    if (modules.size() != 2000
        || !"lib1999".equals(last.get("module"))
        || !"1999".equals(last.get("version").toString())
        || !Boolean.TRUE.equals(last.get("active"))
        || !List.of("lib.jar", "lib-sources.jar").equals(last.get("artifacts"))) {
      throw new AssertionError("Unexpected manifest");
    }
  }

  public static void main(String[] args) throws Exception {
    String input = manifest();
    byte[] bytes = input.getBytes(UTF_8);
    var semantics =
        StarlarkSemantics.builder()
            .setBool(StarlarkSemantics.INTERNAL_BAZEL_ONLY_UTF_8_BYTE_STRINGS, true)
            .build();
    try (var mu = Mutability.create("manifest")) {
      var thread = StarlarkThread.createTransient(mu, semantics);
      Object data =
          args[0].endsWith("encode") ? Json.INSTANCE.decode(input, Starlark.UNBOUND, thread) : null;
      for (int i = 0; i < Integer.parseInt(args[1]); i++) {
        switch (args[0]) {
          case "parse" -> {
            try (var message = JsonSvm.decode(bytes)) {
              if (message.root().member("dependencies").size() != 2000) throw new AssertionError();
            }
          }
          case "decode" -> check(CandidateJson.INSTANCE.decode(input, Starlark.UNBOUND, thread));
          case "stock" -> check(Json.INSTANCE.decode(input, Starlark.UNBOUND, thread));
          case "encode", "candidate-encode" -> {
            String encoded =
                args[0].equals("encode")
                    ? Json.INSTANCE.encode(data, thread)
                    : CandidateJson.INSTANCE.encode(data, thread);
            if (encoded.length() != input.length()
                || !encoded.startsWith("{\"dependencies\":[{\"active\":true,"))
              throw new AssertionError();
          }
          default -> throw new IllegalArgumentException(args[0]);
        }
      }
    }
  }
}
