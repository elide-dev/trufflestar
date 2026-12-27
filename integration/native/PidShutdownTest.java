package com.google.devtools.build.lib.server;

import com.google.devtools.build.lib.vfs.DigestHashFunction;
import com.google.devtools.build.lib.vfs.FileSystemUtils;
import com.google.devtools.build.lib.vfs.Path;
import com.google.devtools.build.lib.vfs.PathFragment;
import com.google.devtools.build.lib.vfs.inmemoryfs.InMemoryFileSystem;
import java.io.IOException;

/** Force a PID watcher tick while the shutdown hook deletes the file, before PGO has flushed. */
public final class PidShutdownTest {
  private static final class Files extends InMemoryFileSystem {
    final Path pid = getPath("/server.pid.txt");
    final PidFileWatcher watcher =
        new PidFileWatcher(
            pid,
            42,
            () -> {
              throw new AssertionError("PID cleanup would halt the server during shutdown");
            });

    Files() {
      super(DigestHashFunction.SHA256);
    }

    @Override
    public boolean delete(PathFragment path) throws IOException {
      boolean deleted = super.delete(path);
      if (deleted && path.equals(pid.asFragment()) && watcher.runPidFileChecks()) {
        throw new AssertionError("PID watcher still active after cleanup");
      }
      return deleted;
    }
  }

  public static void main(String[] args) throws IOException {
    var files = new Files();
    FileSystemUtils.writeContentAsLatin1(files.pid, "42");
    var hooks = ShutdownHooks.createUnregistered();
    hooks.cleanupPidFile(files.pid, files.watcher);
    if (!files.watcher.runPidFileChecks()) throw new AssertionError("PID watcher stopped early");
    hooks.runHooks();
    if (files.pid.exists()) throw new AssertionError("PID file survived normal shutdown");
  }
}
