package com.google.devtools.build.lib.server;

import com.google.devtools.build.lib.server.CommandProtos.RunResponse;
import com.google.protobuf.ByteString;
import dev.elide.truffledata.protobuf.GeneratedOutput;
import io.grpc.KnownLength;
import io.grpc.MethodDescriptor.Marshaller;
import io.grpc.ServerServiceDefinition;
import io.grpc.stub.ServerCalls;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;

/** TruffleData protobuf writer for the command server's frequent output-only messages. */
final class RunResponseCodec implements Marshaller<RunResponse> {
  private final AtomicBoolean trace =
      new AtomicBoolean(Boolean.getBoolean("trufflestar.rpc.trace"));
  private static final Marshaller<RunResponse> PROTO =
      CommandServerGrpc.getRunMethod().getResponseMarshaller();

  static ServerServiceDefinition bind(GrpcServerImpl server) {
    var service = server.bindService();
    if (!Boolean.parseBoolean(System.getProperty("trufflestar.truffledata", "true"))) {
      return service;
    }
    var run = CommandServerGrpc.getRunMethod();
    var result = ServerServiceDefinition.builder(CommandServerGrpc.SERVICE_NAME);
    for (var method : service.getMethods()) {
      if (method.getMethodDescriptor().getFullMethodName().equals(run.getFullMethodName())) {
        var streaming = run.toBuilder().setResponseMarshaller(new RunResponseCodec()).build();
        result.addMethod(streaming, ServerCalls.asyncServerStreamingCall(server::run));
      } else {
        result.addMethod(method);
      }
    }
    return result.build();
  }

  @Override
  public RunResponse parse(InputStream input) {
    return PROTO.parse(input);
  }

  private static final class Frame extends ByteArrayInputStream implements KnownLength {
    Frame(byte[] bytes) {
      super(bytes);
    }
  }

  // All four fields have single-byte tags. Empty proto3 fields are omitted.
  private static int size(ByteString value) {
    return value.isEmpty() ? 0 : 1 + GeneratedOutput.varintSize(value.size()) + value.size();
  }

  private static int write(byte[] bytes, int pos, int field, ByteString value) {
    if (value.isEmpty()) {
      return pos;
    }
    pos = GeneratedOutput.varint(bytes, pos, (field << 3) | 2);
    pos = GeneratedOutput.varint(bytes, pos, value.size());
    value.copyTo(bytes, pos);
    return pos + value.size();
  }

  @Override
  public InputStream stream(RunResponse message) {
    var out = message.getStandardOutput();
    var err = message.getStandardError();
    if (out.isEmpty() && err.isEmpty()) {
      return PROTO.stream(message);
    }
    var cookie = message.getCookieBytes();
    var id = message.getCommandIdBytes();
    int length = size(cookie) + size(out) + size(err) + size(id);
    // Any other serialized field, including extensions, unknown fields and final status,
    // adds at least one byte. Preserve those messages through the generated marshaller.
    if (length != message.getSerializedSize()) {
      return PROTO.stream(message);
    }
    byte[] bytes = new byte[length];
    int pos = write(bytes, 0, RunResponse.COOKIE_FIELD_NUMBER, cookie);
    pos = write(bytes, pos, RunResponse.STANDARD_OUTPUT_FIELD_NUMBER, out);
    pos = write(bytes, pos, RunResponse.STANDARD_ERROR_FIELD_NUMBER, err);
    write(bytes, pos, RunResponse.COMMAND_ID_FIELD_NUMBER, id);
    if (trace.get() && trace.getAndSet(false)) {
      Logger.getLogger("trufflestar.rpc").info("TruffleData encoded RunResponse");
    }
    return new Frame(bytes);
  }
}
