package com.google.devtools.build.lib.util;

import com.google.common.collect.ImmutableMap;
import com.google.devtools.build.lib.actions.cache.ActionCache;
import com.google.devtools.build.lib.actions.cache.CompactPersistentActionCache;
import com.google.devtools.build.lib.clock.JavaClock;
import com.google.devtools.build.lib.vfs.DigestHashFunction;
import com.google.devtools.build.lib.vfs.OutputPermissions;
import com.google.devtools.build.lib.vfs.Path;
import com.google.devtools.build.lib.vfs.PathFragment;
import com.google.devtools.build.lib.vfs.inmemoryfs.InMemoryFileSystem;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Count writes through the real Bazel action cache without timing the filesystem. */
public final class ActionCacheJournalTest {
  private static final class Files extends InMemoryFileSystem {
    final Path root = getPath("/cache");
    final Path data = CompactPersistentActionCache.cacheFile(root);
    final Path journal = CompactPersistentActionCache.journalFile(root);
    final Path timestamps = CompactPersistentActionCache.timestampJournalFile(root);
    final AtomicLong step = new AtomicLong();
    final AtomicLong nanos = new AtomicLong();
    int writes;
    String fail;

    Files() {
      super(DigestHashFunction.SHA256);
    }

    CompactPersistentActionCache open() throws IOException {
      var clock =
          new JavaClock() {
            @Override
            public long nanoTime() {
              return nanos.addAndGet(step.get());
            }
          };
      return CompactPersistentActionCache.create(
          root,
          getPath("/corrupt"),
          getPath("/tmp"),
          clock,
          event -> {
            throw new AssertionError(event);
          });
    }

    @Override
    public synchronized OutputStream getOutputStream(
        PathFragment path, boolean append, boolean internal) throws IOException {
      if (path.getBaseName().equals(fail)) {
        fail = null;
        throw new IOException("injected");
      }
      if (path.equals(journal.asFragment()) || path.equals(timestamps.asFragment())) {
        writes++;
      }
      return super.getOutputStream(path, append, internal);
    }
  }

  private static ActionCache.Entry entry(String key) {
    return new ActionCache.Entry.Builder(
            key, false, ImmutableMap.of(), "", OutputPermissions.READONLY, false)
        .build();
  }

  private static void cleanSave(Files fs, ActionCache cache, boolean stock) throws IOException {
    long size = cache.save();
    fs.data.setLastModifiedTime(1);
    fs.writes = 0;
    if (cache.save() != size) throw new AssertionError("Cache size changed");
    if ((fs.writes > 0) != stock) throw new AssertionError("Clean journal opens: " + fs.writes);
    if (!stock && fs.data.getLastModifiedTime() != 1) {
      throw new AssertionError("Rewrote clean action map");
    }
  }

  private static void small(boolean stock) throws IOException {
    var fs = new Files();
    var cache = fs.open();
    cache.put("one", entry("one"));
    cleanSave(fs, cache, stock);
    if (!fs.data.exists() || fs.journal.exists()) throw new AssertionError("Expected full save");
    fs.data.delete();
    cache.save();
    cache = fs.open();
    if (cache.get("one") == null) throw new AssertionError("Missing map was not restored");
    cache.remove("one");
    cache.save();
    if (fs.open().get("one") != null) throw new AssertionError("Lost deletion");
  }

  private static void retained(boolean stock) throws IOException {
    var fs = new Files();
    var cache = fs.open();
    for (int i = 0; i < 512; i++) cache.put("k" + i, entry("old"));
    cache.save();
    cache.put("extra", entry("extra"));
    cleanSave(fs, cache, stock);
    if (!fs.journal.exists() || !fs.timestamps.exists()) throw new AssertionError("Lost journal");
    var next = fs.open();
    if (next.get("extra") == null || fs.journal.exists()) throw new AssertionError("Replay failed");

    // Advance past the periodic flush interval on each clock read. Only puts overlap.
    fs.step.set(4_000_000_000L);
    var update = entry("new");
    var task =
        CompletableFuture.runAsync(() -> {
          for (int i = 0; i < 16; i++) next.put("k" + i, update);
        });
    for (int i = 16; i < 32; i++) next.put("k" + i, update);
    task.join();
    next.save();
    if (fs.journal.exists()) throw new AssertionError("Expected journal compaction");
    var reloaded = fs.open();
    for (int i = 0; i < 32; i++) {
      if (!Arrays.equals(reloaded.get("k" + i).getDigest(), update.getDigest())) {
        throw new AssertionError("Lost concurrent update " + i);
      }
    }
  }

  private static void expectFailure(ActionCache cache) throws IOException {
    try {
      cache.save();
      throw new AssertionError("Lost deferred write error");
    } catch (IOException expected) {
      if (!expected.getMessage().contains("injected")) throw expected;
    }
  }

  private static void errors(boolean stock) throws IOException {
    var fs = new Files();
    var cache = fs.open();
    cache.put("seed", entry("seed"));
    cache.save();
    cache.put("one", entry("one"));
    fs.fail = fs.journal.getBaseName();
    cache.save();
    expectFailure(cache);
    cache.save();
    cache = fs.open();
    if (cache.get("one") == null) throw new AssertionError("Lost retry");

    // Bazel logs an informational integrity diagnostic on every save after clearing the index.
    Logger.getLogger(CompactPersistentActionCache.class.getName()).setLevel(Level.WARNING);
    fs.fail = "action_cache.tmp";
    cache.clear();
    expectFailure(cache);
    cleanSave(fs, cache, stock);
    if (fs.open().size() != 0) throw new AssertionError("Lost clear");
  }

  public static void main(String[] args) throws IOException {
    boolean stock = args.length > 0 && args[0].equals("stock");
    small(stock);
    retained(stock);
    errors(stock);
  }
}
