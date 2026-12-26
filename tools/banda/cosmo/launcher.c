// One APE, one unmodified, pinned native Banda executable per supported host.
#include <cosmo.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <signal.h>
#include <spawn.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <unistd.h>
#ifdef __x86_64__
#include "libc/nt/runtime.h"
#endif

struct Payload {
  const char *target;
  uint8_t digest[BLAKE2B256_DIGEST_LENGTH];
};
#include "payloads.h"

static const char *host(void) {
#ifdef __aarch64__
  if (IsXnu()) return "darwin-arm64";
  if (IsLinux()) return "linux-arm64";
#elif defined(__x86_64__)
  if (IsXnu()) return "darwin-x86_64";
  if (IsLinux()) return "linux-x86_64";
  // The APE's PE entry is x64, including under Windows on ARM emulation.
  if (IsWindows()) {
    uint16_t process, native;
    if (IsWow64Process2(GetCurrentProcess(), &process, &native)) {
      if (native == 0xaa64) return "windows-arm64";
      if (native == 0x8664) return "windows-x86_64";
    }
  }
#endif
  return "unknown OS or CPU";
}

static int extract(int src, int dst, const struct Payload *payload) {
  static unsigned char buffer[256 * 1024];
  struct Blake2b hash;
  BLAKE2B256_Init(&hash);
  for (;;) {
    ssize_t n = read(src, buffer, sizeof(buffer));
    if (n == -1 && errno == EINTR) continue;
    if (n == -1) return -1;
    if (!n) break;
    BLAKE2B256_Update(&hash, buffer, n);
    for (ssize_t pos = 0; pos < n;) {
      ssize_t count = write(dst, buffer + pos, n - pos);
      if (count == -1 && errno == EINTR) continue;
      if (count <= 0) return -1;
      pos += count;
    }
  }
  uint8_t digest[BLAKE2B256_DIGEST_LENGTH];
  BLAKE2B256_Final(&hash, digest);
  if (memcmp(digest, payload->digest, sizeof(digest))) {
    fprintf(stderr, "Banda: payload digest mismatch for %s\n", payload->target);
    errno = EIO;
    return -1;
  }
  return 0;
}

static int launch(char *path, char **argv) {
  int pid, status;
  argv[0] = path;
  int err = posix_spawn(&pid, path, NULL, NULL, argv, environ);
  if (err) {
    errno = err;
    return -1;
  }
  // Let the native client handle terminal interrupts. Keep its file alive
  // until it exits so it can locate its own embedded installation archive.
  signal(SIGINT, SIG_IGN);
  signal(SIGQUIT, SIG_IGN);
  while (waitpid(pid, &status, 0) == -1)
    if (errno != EINTR) return -1;
  return WIFEXITED(status) ? WEXITSTATUS(status) : 128 + WTERMSIG(status);
}

static int unpack(const struct Payload *payload, const char *path) {
  char member[80];
  snprintf(member, sizeof(member), "/zip/banda/%s", payload->target);
  int src = open(member, O_RDONLY | O_CLOEXEC);
  if (src == -1) return -1;
  int dst = open(path, O_CREAT | O_EXCL | O_WRONLY | O_CLOEXEC, 0500);
  if (dst == -1) {
    close(src);
    return -1;
  }
  int result = extract(src, dst, payload);
  if (close(dst)) result = -1;
  close(src);
  return result;
}

int main(int argc, char **argv) {
  const char *target = host();
  const struct Payload *payload = NULL;
  for (size_t i = 0; i < sizeof(payloads) / sizeof(payloads[0]); ++i)
    if (!strcmp(payloads[i].target, target)) payload = &payloads[i];
  if (!payload) {
    fprintf(stderr, "Banda: no bundled native executable for %s\n", target);
    return 126;
  }

  const char *install = NULL;
  if (argc > 1 && !strcmp(argv[1], "--banda-install")) {
    if (argc != 3 || !*argv[2]) {
      fprintf(stderr, "Usage: %s --banda-install PATH\n", argv[0]);
      return 2;
    }
    install = argv[2];
  }

  // A fresh private directory for every invocation. Stage installs on the
  // destination filesystem so link() can publish atomically without replacing
  // a file (including a dangling symlink) at the requested path.
  struct stat st;
  if (!IsWindows() && (stat("/tmp", &st) || st.st_uid || !(st.st_mode & S_ISVTX))) {
    fprintf(stderr, "Banda requires a root-owned sticky /tmp\n");
    return 126;
  }
  char dir[PATH_MAX], path[PATH_MAX + sizeof("/bazel.exe")];
  const char *tmp = IsWindows() ? __get_tmpdir() : "/tmp";
  int n = install ? snprintf(dir, sizeof(dir), "%s.XXXXXXXXXX", install)
                  : snprintf(dir, sizeof(dir), "%s/banda.XXXXXXXXXX", tmp);
  if (n < 0 || (size_t)n >= sizeof(dir)) {
    fprintf(stderr, "Banda: path too long\n");
    return 126;
  }
  if (!mkdtemp(dir)) {
    perror("Banda: create private directory");
    return 126;
  }
  snprintf(path, sizeof(path), "%s/bazel%s", dir, IsWindows() ? ".exe" : "");
  int result = -1;
  if (!unpack(payload, path))
    result = install ? link(path, install) : launch(path, argv);
  if (result < 0) perror(install ? "Banda: install" : "Banda: unpack or launch");
  if (unlink(path) && errno != ENOENT)
    fprintf(stderr, "Banda: cannot remove %s: %s\n", path, strerror(errno));
  if (rmdir(dir))
    fprintf(stderr, "Banda: cannot remove %s: %s\n", dir, strerror(errno));
  return result < 0 ? 126 : result;
}
