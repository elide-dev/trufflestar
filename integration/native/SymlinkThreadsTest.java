package com.google.devtools.build.lib.skyframe;

import com.google.common.eventbus.EventBus;
import com.google.devtools.build.lib.cmdline.IgnoredSubdirectories;
import com.google.devtools.build.lib.vfs.DigestHashFunction;
import com.google.devtools.build.lib.vfs.Root;
import com.google.devtools.build.lib.vfs.inmemoryfs.InMemoryFileSystem;
import java.util.HashSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

/** Check the actual per-build symlink workers and their shutdown in Bazel's package roots. */
public final class SymlinkThreadsTest {
  public static void main(String[] args) throws Exception {
    var fs = new InMemoryFileSystem(DigestHashFunction.SHA256);
    var roots =
        IncrementalPackageRoots.createAndRegisterToEventBus(
            fs.getPath("/execroot"),
            Root.fromPath(fs.getPath("/workspace")),
            new EventBus(),
            "bazel-",
            IgnoredSubdirectories.EMPTY,
            /* useSiblingRepositoryLayout= */ false,
            /* allowExternalRepositories= */ true);
    ExecutorService pool;
    try {
      var field = IncrementalPackageRoots.class.getDeclaredField("symlinkPlantingPool");
      field.setAccessible(true);
      pool = (ExecutorService) field.get(roots);
      int expected = Math.min(8, Runtime.getRuntime().availableProcessors());
      var workers = new HashSet<Thread>();
      // A fixed ThreadPoolExecutor creates a worker on each submission up to its core size,
      // even when an earlier worker is idle. One more submission must reuse a worker.
      for (int i = 0; i <= expected; i++) {
        Thread worker = pool.submit(Thread::currentThread).get(10, TimeUnit.SECONDS);
        if (!worker.getName().startsWith("Non-eager Symlink planter ")) {
          throw new AssertionError("Unexpected symlink worker " + worker);
        }
        workers.add(worker);
      }
      if (workers.size() != expected) {
        throw new AssertionError(
            "Expected " + expected + " symlink workers, got " + workers.size());
      }
    } finally {
      roots.shutdown();
    }
    if (!pool.isTerminated()) throw new AssertionError("Symlink workers survived shutdown");
  }
}
