import com.google.devtools.build.lib.buildeventstream.BuildEventStreamProtos.BuildEvent;
import java.io.BufferedInputStream;
import java.nio.file.Files;
import java.nio.file.Path;

/** Decode the complete stream with the stock Bazel schema, outside the native process. */
final class ReadEvents {
  public static void main(String[] args) throws Exception {
    for (String path : args) {
      try (var input = new BufferedInputStream(Files.newInputStream(Path.of(path)))) {
        int count = 0;
        boolean last = false;
        for (BuildEvent event; (event = BuildEvent.parseDelimitedFrom(input)) != null; ) {
          if (last) throw new IllegalStateException("event after last message");
          count++;
          last = event.getLastMessage();
          if (event.hasFinished())
            System.out.println("exit " + event.getFinished().getExitCode().getCode());
          if (event.hasTestSummary())
            System.out.println("test " + event.getTestSummary().getOverallStatus());
        }
        if (!last) throw new IllegalStateException("missing last message");
        System.out.println("count " + count);
      }
    }
  }
}
