package com.google.devtools.build.lib.server;

import com.google.devtools.build.lib.server.CommandProtos.RunResponse;
import com.google.protobuf.Any;
import com.google.protobuf.ByteString;
import com.google.protobuf.UnknownFieldSet;
import io.grpc.KnownLength;
import java.io.IOException;
import java.util.Arrays;
import java.util.Random;

/** Compare with the exact generated protobuf classes shipped in Bazel's server JAR. */
public final class RunResponseCodecTest {
  private static final RunResponseCodec CODEC = new RunResponseCodec();

  private static void check(RunResponse response) throws IOException {
    try (var stream = CODEC.stream(response)) {
      if (!(stream instanceof KnownLength)
          || stream.available() != response.getSerializedSize()
          || !Arrays.equals(stream.readAllBytes(), response.toByteArray())) {
        throw new AssertionError(
            "RunResponse wire mismatch at size " + response.getSerializedSize());
      }
    }
    if (!CODEC.parse(CODEC.stream(response)).equals(response)) {
      throw new AssertionError("RunResponse round trip failed");
    }
  }

  public static void main(String[] args) throws IOException {
    var random = new Random(42);
    check(RunResponse.getDefaultInstance());
    for (int size : new int[] {0, 1, 127, 128, 8191, 8192, 8193, 16383, 16384, 65536}) {
      byte[] data = new byte[size];
      random.nextBytes(data);
      var chunk = ByteString.copyFrom(data);
      var message = RunResponse.newBuilder().setStandardOutput(chunk);
      check(message.build());
      message.setCookie("cookie").setCommandId("id-λ").setStandardError(chunk);
      check(message.build());
      message.clearStandardOutput();
      check(message.build());
      check(message.clone().setFinished(true).setExitCode(-1).build());
      check(message.clone().addCommandExtensions(Any.getDefaultInstance()).build());
      check(
          message
              .setUnknownFields(UnknownFieldSet.newBuilder().mergeVarintField(77, 42).build())
              .build());
    }
  }
}
