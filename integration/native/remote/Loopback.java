import build.bazel.remote.execution.v2.Action;
import build.bazel.remote.execution.v2.ActionCacheGrpc;
import build.bazel.remote.execution.v2.ActionResult;
import build.bazel.remote.execution.v2.CacheCapabilities;
import build.bazel.remote.execution.v2.CapabilitiesGrpc;
import build.bazel.remote.execution.v2.Command;
import build.bazel.remote.execution.v2.ContentAddressableStorageGrpc;
import build.bazel.remote.execution.v2.Digest;
import build.bazel.remote.execution.v2.DigestFunction;
import build.bazel.remote.execution.v2.Directory;
import build.bazel.remote.execution.v2.ExecuteRequest;
import build.bazel.remote.execution.v2.ExecuteResponse;
import build.bazel.remote.execution.v2.ExecutionCapabilities;
import build.bazel.remote.execution.v2.ExecutionGrpc;
import build.bazel.remote.execution.v2.FindMissingBlobsRequest;
import build.bazel.remote.execution.v2.FindMissingBlobsResponse;
import build.bazel.remote.execution.v2.GetActionResultRequest;
import build.bazel.remote.execution.v2.GetCapabilitiesRequest;
import build.bazel.remote.execution.v2.OutputFile;
import build.bazel.remote.execution.v2.ServerCapabilities;
import build.bazel.semver.SemVer;
import com.google.bytestream.ByteStreamGrpc;
import com.google.bytestream.ByteStreamProto.ReadRequest;
import com.google.bytestream.ByteStreamProto.ReadResponse;
import com.google.bytestream.ByteStreamProto.WriteRequest;
import com.google.bytestream.ByteStreamProto.WriteResponse;
import com.google.common.hash.Hashing;
import com.google.devtools.build.lib.buildeventstream.BuildEventStreamProtos.BuildEvent;
import com.google.devtools.build.v1.PublishBuildEventGrpc;
import com.google.devtools.build.v1.PublishBuildToolEventStreamRequest;
import com.google.devtools.build.v1.PublishBuildToolEventStreamResponse;
import com.google.devtools.build.v1.PublishLifecycleEventRequest;
import com.google.devtools.build.v1.StreamId;
import com.google.longrunning.Operation;
import com.google.protobuf.Any;
import com.google.protobuf.ByteString;
import com.google.protobuf.Empty;
import com.google.protobuf.InvalidProtocolBufferException;
import io.grpc.Status;
import io.grpc.netty.NettyServerBuilder;
import io.grpc.stub.StreamObserver;
import java.io.File;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/** Single-fixture REAPI and BES endpoint. Only the exact probe action can run. */
final class Loopback
    implements CapabilitiesGrpc.AsyncService,
        ContentAddressableStorageGrpc.AsyncService,
        ByteStreamGrpc.AsyncService,
        ActionCacheGrpc.AsyncService,
        ExecutionGrpc.AsyncService,
        PublishBuildEventGrpc.AsyncService {
  private final Map<Digest, ByteString> blobs = new ConcurrentHashMap<>();
  private final Map<Digest, ActionResult> cache = new ConcurrentHashMap<>();

  public static void main(String[] args) throws Exception {
    var api = new Loopback();
    var server =
        NettyServerBuilder.forAddress(new InetSocketAddress("127.0.0.1", 0))
            .useTransportSecurity(new File("cert.pem"), new File("key.pem"))
            .addService(CapabilitiesGrpc.bindService(api))
            .addService(ContentAddressableStorageGrpc.bindService(api))
            .addService(ByteStreamGrpc.bindService(api))
            .addService(ActionCacheGrpc.bindService(api))
            .addService(ExecutionGrpc.bindService(api))
            .addService(PublishBuildEventGrpc.bindService(api))
            .build()
            .start();
    System.out.println(server.getPort());
    try {
      System.in.read();
    } finally {
      server.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
    }
  }

  private static <T> void send(StreamObserver<T> out, T response) {
    out.onNext(response);
    out.onCompleted();
  }

  @Override
  public void getCapabilities(
      GetCapabilitiesRequest request, StreamObserver<ServerCapabilities> out) {
    System.out.println("capabilities");
    var sha = DigestFunction.Value.SHA256;
    send(
        out,
        ServerCapabilities.newBuilder()
            .setLowApiVersion(SemVer.newBuilder().setMajor(2))
            .setHighApiVersion(SemVer.newBuilder().setMajor(2).setMinor(3))
            .setCacheCapabilities(CacheCapabilities.newBuilder().addDigestFunctions(sha))
            .setExecutionCapabilities(
                ExecutionCapabilities.newBuilder()
                    .setDigestFunction(sha)
                    .addDigestFunctions(sha)
                    .setExecEnabled(true))
            .build());
  }

  @Override
  public void findMissingBlobs(
      FindMissingBlobsRequest request, StreamObserver<FindMissingBlobsResponse> out) {
    var response = FindMissingBlobsResponse.newBuilder();
    for (var digest : request.getBlobDigestsList())
      if (!blobs.containsKey(digest)) response.addMissingBlobDigests(digest);
    send(out, response.build());
  }

  private static Digest digest(ByteString bytes) {
    String hash = Hashing.sha256().hashBytes(bytes.toByteArray()).toString();
    return Digest.newBuilder().setHash(hash).setSizeBytes(bytes.size()).build();
  }

  private static Digest resource(String name) {
    var parts = name.split("/");
    int n = parts.length;
    if (n < 3 || !parts[n - 3].equals("blobs"))
      throw new IllegalArgumentException("unexpected resource");
    return Digest.newBuilder()
        .setHash(parts[n - 2])
        .setSizeBytes(Long.parseLong(parts[n - 1]))
        .build();
  }

  @Override
  public StreamObserver<WriteRequest> write(StreamObserver<WriteResponse> out) {
    return new StreamObserver<>() {
      Digest key;
      ByteString data = ByteString.EMPTY;
      boolean finished;

      @Override
      public void onNext(WriteRequest request) {
        if (key == null) key = resource(request.getResourceName());
        if (finished
            || request.getWriteOffset() != data.size()
            || key.getSizeBytes() > 1_000_000
            || data.size() + (long) request.getData().size() > key.getSizeBytes())
          throw Status.INVALID_ARGUMENT.asRuntimeException();
        data = data.concat(request.getData());
        finished = request.getFinishWrite();
      }

      @Override
      public void onCompleted() {
        if (!finished || !digest(data).equals(key)) {
          out.onError(Status.DATA_LOSS.asRuntimeException());
          return;
        }
        blobs.put(key, data);
        System.out.println("write " + key.getHash());
        send(out, WriteResponse.newBuilder().setCommittedSize(data.size()).build());
      }

      @Override
      public void onError(Throwable error) {}
    };
  }

  @Override
  public void read(ReadRequest request, StreamObserver<ReadResponse> out) {
    var key = resource(request.getResourceName());
    if (Files.exists(Path.of("deny-read"))) {
      System.out.println("denied read " + key.getHash());
      out.onError(
          Status.PERMISSION_DENIED.withDescription("probe download rejected").asRuntimeException());
      return;
    }
    var data = blobs.get(key);
    if (request.getReadOffset() != 0 || request.getReadLimit() != 0) {
      out.onError(Status.UNIMPLEMENTED.asRuntimeException());
      return;
    }
    if (data == null) {
      out.onError(Status.NOT_FOUND.asRuntimeException());
      return;
    }
    System.out.println("read " + key.getHash());
    send(out, ReadResponse.newBuilder().setData(data).build());
  }

  @Override
  public void getActionResult(GetActionResultRequest request, StreamObserver<ActionResult> out) {
    var key = request.getActionDigest();
    var result = cache.get(key);
    if (result == null) {
      System.out.println("miss " + key.getHash());
      out.onError(Status.NOT_FOUND.asRuntimeException());
    } else {
      System.out.println("hit " + key.getHash());
      send(out, result);
    }
  }

  private ActionResult run(Digest key) throws Exception {
    var action = Action.parseFrom(blobs.get(key));
    var command = Command.parseFrom(blobs.get(action.getCommandDigest()));
    var root = Directory.parseFrom(blobs.get(action.getInputRootDigest()));
    // Never execute arbitrary commands, paths or environment variables supplied over gRPC.
    var output = command.getArguments(4);
    var argv = List.of("/bin/sh", "-c", "/usr/bin/tr a-z A-Z < input > \"$1\"", "probe", output);
    if (!command.getArgumentsList().equals(argv)
        || !command.getWorkingDirectory().isEmpty()
        || !output.matches("bazel-out/[a-zA-Z0-9_+-]+/bin/result")
        || !command.getOutputPathsList().equals(List.of(output))
        || root.getDirectoriesCount() != 0
        || root.getSymlinksCount() != 0
        || root.getFilesCount() != 1
        || !root.getFiles(0).getName().equals("input"))
      throw new IllegalArgumentException("unexpected probe command or inputs");

    var work = Files.createTempDirectory(Path.of("."), "worker-");
    var target = work.resolve(output);
    Files.createDirectories(target.getParent());
    Files.write(work.resolve("input"), blobs.get(root.getFiles(0).getDigest()).toByteArray());
    var builder = new ProcessBuilder(argv).directory(work.toFile());
    builder.environment().clear();
    var process = builder.start();
    if (!process.waitFor(5, TimeUnit.SECONDS)) {
      process.destroyForcibly();
      throw new IllegalStateException("worker timed out");
    }
    if (process.exitValue() != 0) throw new IllegalStateException("worker action failed");
    var bytes = ByteString.copyFrom(Files.readAllBytes(target));
    var id = digest(bytes);
    blobs.put(id, bytes);
    System.out.println("executed " + key.getHash() + " " + id.getHash());
    return ActionResult.newBuilder()
        .addOutputFiles(OutputFile.newBuilder().setPath(output).setDigest(id))
        .build();
  }

  @Override
  public void execute(ExecuteRequest request, StreamObserver<Operation> out) {
    if (request.getInstanceName().equals("deny")) {
      System.out.println("denied execution");
      out.onError(
          Status.PERMISSION_DENIED
              .withDescription("probe execution rejected")
              .asRuntimeException());
      return;
    }
    try {
      var key = request.getActionDigest();
      var result = run(key);
      cache.put(key, result);
      var response = ExecuteResponse.newBuilder().setResult(result).build();
      send(
          out,
          Operation.newBuilder()
              .setName("operations/probe")
              .setDone(true)
              .setResponse(Any.pack(response))
              .build());
    } catch (Exception e) {
      e.printStackTrace();
      out.onError(Status.INTERNAL.withDescription(e.toString()).asRuntimeException());
    }
  }

  @Override
  public void publishLifecycleEvent(
      PublishLifecycleEventRequest request, StreamObserver<Empty> out) {
    System.out.println("lifecycle " + request.getBuildEvent().getEvent().getEventCase());
    send(out, Empty.getDefaultInstance());
  }

  @Override
  public StreamObserver<PublishBuildToolEventStreamRequest> publishBuildToolEventStream(
      StreamObserver<PublishBuildToolEventStreamResponse> out) {
    return new StreamObserver<>() {
      StreamId stream;
      int sequence;
      boolean started;
      boolean last;
      boolean finished;
      boolean rejected;
      int code = -1;

      @Override
      public void onNext(PublishBuildToolEventStreamRequest request) {
        if (rejected) return;
        if (Files.exists(Path.of("deny-bes"))) {
          rejected = true;
          System.out.println("denied events");
          out.onError(
              Status.PERMISSION_DENIED
                  .withDescription("probe events rejected")
                  .asRuntimeException());
          return;
        }
        var item = request.getOrderedBuildEvent();
        if (stream == null) stream = item.getStreamId();
        if (!stream.equals(item.getStreamId())
            || item.getSequenceNumber() != ++sequence
            || finished) throw Status.INVALID_ARGUMENT.asRuntimeException();
        var event = item.getEvent();
        if (event.hasBazelEvent()) {
          if (last) throw Status.INVALID_ARGUMENT.asRuntimeException();
          try {
            var message = BuildEvent.parseFrom(event.getBazelEvent().getValue());
            if (message.hasStarted()) {
              if (started || !message.getStarted().getUuid().equals(stream.getInvocationId()))
                throw Status.INVALID_ARGUMENT.asRuntimeException();
              started = true;
            }
            if (message.hasFinished()) {
              if (!started || code >= 0) throw Status.INVALID_ARGUMENT.asRuntimeException();
              code = message.getFinished().getExitCode().getCode();
            }
            last = message.getLastMessage();
          } catch (InvalidProtocolBufferException e) {
            throw Status.DATA_LOSS.withCause(e).asRuntimeException();
          }
        }
        if (event.hasComponentStreamFinished()) {
          if (!started || !last || code < 0)
            throw Status.DATA_LOSS.withDescription("incomplete BEP stream").asRuntimeException();
          finished = true;
        }
        out.onNext(
            PublishBuildToolEventStreamResponse.newBuilder()
                .setStreamId(stream)
                .setSequenceNumber(sequence)
                .build());
      }

      @Override
      public void onCompleted() {
        if (rejected) return;
        if (!finished) {
          out.onError(
              Status.DATA_LOSS.withDescription("missing final sequence").asRuntimeException());
          return;
        }
        System.out.println("events " + stream.getInvocationId() + " " + sequence + " " + code);
        out.onCompleted();
      }

      @Override
      public void onError(Throwable error) {}
    };
  }
}
