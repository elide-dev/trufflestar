package dev.trufflestar.bazel;

import build.bazel.remote.execution.v2.ActionResult;
import build.bazel.remote.execution.v2.Digest;
import build.bazel.remote.execution.v2.Directory;
import build.bazel.remote.execution.v2.DirectoryNode;
import build.bazel.remote.execution.v2.FileNode;
import build.bazel.remote.execution.v2.OutputDirectory;
import build.bazel.remote.execution.v2.Tree;
import com.google.devtools.build.lib.remote.Store;
import com.google.devtools.build.lib.remote.common.RemoteCacheClient.ActionKey;
import com.google.devtools.build.lib.remote.disk.DiskCacheClient;
import com.google.devtools.build.lib.remote.util.DigestUtil;
import com.google.devtools.build.lib.vfs.DigestHashFunction;
import com.google.devtools.build.lib.vfs.Path;
import com.google.devtools.build.lib.vfs.PathFragment;
import com.google.devtools.build.lib.vfs.SyscallCache;
import com.google.devtools.build.lib.vfs.inmemoryfs.InMemoryFileSystem;
import com.google.protobuf.ByteString;
import com.google.protobuf.InvalidProtocolBufferException;
import com.google.protobuf.UnknownFieldSet;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutionException;

/** Exercise the real disk cache and count VFS timestamp updates without timing a filesystem. */
public final class DiskCacheTreeTest {
  private static final DigestUtil DIGESTS =
      new DigestUtil(SyscallCache.NO_CACHE, DigestHashFunction.SHA256);
  private static final ByteString CONTENT = ByteString.copyFromUtf8("shared content");
  private static final Digest SHARED = DIGESTS.compute(CONTENT);
  private static final int COPIES = 4096;

  private static final class Cache extends InMemoryFileSystem implements AutoCloseable {
    final DiskCacheClient client;
    final Map<PathFragment, Integer> updates = new HashMap<>();
    PathFragment failure;

    Cache(boolean strict) throws IOException {
      super(DigestHashFunction.SHA256);
      client = new DiskCacheClient(getPath("/disk-cache"), DIGESTS, strict);
    }

    @Override
    public synchronized void setLastModifiedTime(PathFragment path, long time) throws IOException {
      updates.merge(path, 1, Integer::sum);
      if (path.equals(failure)) throw new IOException("injected timestamp error");
      super.setLastModifiedTime(path, time);
    }

    Path cas(Digest digest) {
      return client.toPath(digest, Store.CAS);
    }

    void expect(Digest digest, int count) {
      int actual = updates.getOrDefault(cas(digest).asFragment(), 0);
      if (actual != count) {
        throw new AssertionError(
            "Expected " + count + " timestamps for " + digest + ", got " + actual);
      }
    }

    ActionResult put(ByteString bytes) throws Exception {
      Digest tree = DIGESTS.compute(bytes);
      client.uploadBlob(tree, bytes).get();
      ActionResult result =
          ActionResult.newBuilder()
              .addOutputDirectories(OutputDirectory.newBuilder().setPath("out").setTreeDigest(tree))
              .build();
      client.uploadActionResult(new ActionKey(DIGESTS.compute(result)), result).get();
      return result;
    }

    ActionResult read(ActionResult result) throws Exception {
      updates.clear();
      return client.downloadActionResult(new ActionKey(DIGESTS.compute(result))).get();
    }

    @Override
    public void close() {
      client.close();
    }
  }

  private static FileNode file(String name, Digest digest) {
    return FileNode.newBuilder().setName(name).setDigest(digest).build();
  }

  private static ByteString tree() {
    var root =
        Directory.newBuilder()
            .addFiles(file("empty", DIGESTS.compute(ByteString.EMPTY)))
            .addFiles(file("origin", SHARED));
    var tree = Tree.newBuilder();
    for (String name : new String[] {"a", "b"}) {
      var child = Directory.newBuilder();
      for (int n = 0; n < COPIES / 2; n++) {
        child.addFiles(file(name + (10000 + n), SHARED));
      }
      tree.addChildren(child);
      root.addDirectories(
          DirectoryNode.newBuilder().setName(name).setDigest(DIGESTS.compute(child.build())));
    }
    tree.setRoot(root);
    tree.mergeUnknownFields(UnknownFieldSet.newBuilder().mergeVarintField(999, 123).build());
    return tree.build().toByteString();
  }

  private static void hit(boolean deduplicate) throws Exception {
    try (var cache = new Cache(true)) {
      cache.client.uploadBlob(SHARED, CONTENT).get();
      var result = cache.put(tree());
      cache.cas(SHARED).setLastModifiedTime(0);
      if (!result.equals(cache.read(result)) || cache.cas(SHARED).getLastModifiedTime() == 0) {
        throw new AssertionError("Missing result or stale timestamp");
      }
      cache.expect(DIGESTS.compute(ByteString.EMPTY), 0);
      cache.expect(SHARED, deduplicate ? 1 : COPIES + 1);
      // A successful lookup must never cover an eviction between commands.
      cache.cas(SHARED).delete();
      if (cache.read(result) != null) throw new AssertionError("Stale result after eviction");
      cache.expect(SHARED, 1);
    }
  }

  private static void missing(boolean strict, boolean deduplicate) throws Exception {
    try (var cache = new Cache(strict)) {
      // Find a distinct digest in the same slot. It must still be checked.
      ByteString contents;
      Digest absent;
      int n = 0;
      do {
        contents = ByteString.copyFromUtf8("missing" + n++);
        absent = DIGESTS.compute(contents);
      } while ((absent.getHash().hashCode() & 255) != (SHARED.getHash().hashCode() & 255));
      var tail = ByteString.copyFromUtf8("later");
      var last = DIGESTS.compute(tail);
      cache.client.uploadBlob(SHARED, CONTENT).get();
      cache.client.uploadBlob(last, tail).get();
      var root =
          Directory.newBuilder()
              .addFiles(file("a", SHARED))
              .addFiles(file("b", absent))
              .addFiles(file("c", absent))
              .addFiles(file("d", SHARED))
              .addFiles(file("e", last));
      var result = cache.put(Tree.newBuilder().setRoot(root).build().toByteString());
      ActionResult actual = cache.read(result);
      if (strict ? actual != null : !result.equals(actual))
        throw new AssertionError("Wrong miss policy");
      cache.expect(absent, strict ? 1 : 2);
      cache.expect(last, strict ? 0 : 1);
      // After the missing blob arrives it can evict the first digest from its slot.
      cache.client.uploadBlob(absent, contents).get();
      if (!result.equals(cache.read(result))) throw new AssertionError("Missing repaired tree");
      cache.expect(SHARED, 2);
      cache.expect(absent, deduplicate ? 1 : 2);
      cache.expect(last, 1);
      cache.cas(result.getOutputDirectories(0).getTreeDigest()).delete();
      actual = cache.read(result);
      if (strict ? actual != null : !result.equals(actual))
        throw new AssertionError("Wrong tree miss policy");
      cache.expect(SHARED, 0);
    }
  }

  private static void errors() throws Exception {
    try (var cache = new Cache(false)) {
      var bytes = tree();
      var broken = cache.put(bytes.substring(0, bytes.size() - 1));
      try {
        cache.read(broken);
        throw new AssertionError("Accepted a truncated tree");
      } catch (ExecutionException e) {
        if (!(e.getCause() instanceof InvalidProtocolBufferException)) throw e;
      }
      cache.expect(SHARED, 0);
      var result = cache.put(bytes);
      cache.failure = cache.cas(SHARED).asFragment();
      try {
        cache.read(result);
        throw new AssertionError("Suppressed an I/O error");
      } catch (ExecutionException e) {
        if (!(e.getCause() instanceof IOException)
            || !"injected timestamp error".equals(e.getCause().getMessage())) throw e;
      }
    }
  }

  public static void main(String[] args) throws Exception {
    boolean stock = args.length == 1 && args[0].equals("stock");
    System.clearProperty("trufflestar.diskCache.deduplicate");
    hit(false);
    missing(true, false);
    missing(false, false);
    errors();
    if (!stock) {
      System.setProperty("trufflestar.diskCache.deduplicate", "true");
      hit(true);
      missing(true, true);
      missing(false, true);
      errors();
      System.setProperty("trufflestar.diskCache.deduplicate", "false");
      hit(false);
    }
    System.out.println("Disk-cache tree checks passed (" + (stock ? "stock" : "patched") + ")");
  }
}
