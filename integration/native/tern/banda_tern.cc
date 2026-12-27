#include "src/main/cpp/banda_tern.h"

#include <cstdio>
#include <string>

#include "src/main/cpp/util/exit_code.h"

#ifndef _WIN32
#include <sys/stat.h>
#include <unistd.h>

#include <vector>

#include "src/main/cpp/blaze_util_platform.h"
#endif

namespace blaze {
namespace {

constexpr char kUsage[] =
    "Usage: banda tern [status | --help]\n"
    "       banda tern {build|test|run|query|cquery} [args...]\n";

#ifndef _WIN32
constexpr char kSetup[] =
    "Install Node.js 22+ on PATH and download the Bazel plugin from\n"
    "https://github.com/sgammon/bazel-tern/releases/download/v0.5.0/"
    "bazel-tern-plugin.tar.gz\n"
    "Verify its SHA-256 before extracting in an empty directory.\n"
    "  04a4e3f931e83c57c3253572c67844c6b7b386784e338620d2f489837f97b9d8\n"
    "  tar -xzf bazel-tern-plugin.tar.gz\n"
    "  tern plugin install ./bazel\n"
    "Open a new zsh tab in Tern and run 'banda tern build //...'.\n"
    "Pipes and TERN_TSP=0 select the plain Banda CLI.\n";

std::string Dispatcher(const std::string& root) {
  if (root.empty() || root.front() != '/') return {};
  std::string path = root + "/dispatch.mjs";
  struct stat st;
  if (stat(path.c_str(), &st) || !S_ISREG(st.st_mode) ||
      access(path.c_str(), R_OK)) {
    return {};
  }
  return path;
}
#endif

}  // namespace

std::optional<int> Tern(int argc, char** argv) {
  const std::string command = argc > 2 ? argv[2] : "status";
  if (argc <= 3 && (command == "status" || command == "help" ||
                    command == "--help" || command == "-h")) {
    std::fputs(kUsage, stdout);
#ifdef _WIN32
    std::puts("Tern dispatch is unavailable here. Commands use the plain CLI.");
#else
    std::puts(Dispatcher(GetEnv("TERN_BAZEL_ROOT")).empty()
                  ? "Tern Bazel plugin unavailable in this shell."
                  : "Tern Bazel plugin detected in this shell.");
    std::fputs(kSetup, stdout);
#endif
    return blaze_exit_code::SUCCESS;
  }
  // The dispatcher will re-enter this executable with the command as argv[1].
  // Never forward the wrapper itself or allow a nested "tern" invocation.
  if (command != "build" && command != "test" && command != "run" &&
      command != "query" && command != "cquery") {
    std::fputs(kUsage, stderr);
    return blaze_exit_code::BAD_ARGV;
  }
#ifdef _WIN32
  return std::nullopt;
#else
  if (!isatty(STDIN_FILENO) || !isatty(STDOUT_FILENO) ||
      GetEnv("TERN_TSP") == "0") {
    return std::nullopt;
  }
  const std::string root = GetEnv("TERN_BAZEL_ROOT");
  if (root.empty()) {
    std::fputs(
        "No Tern plugin in this shell. Using the plain Banda CLI. "
        "Run 'banda tern' for setup.\n",
        stderr);
    return std::nullopt;
  }
  std::string script = Dispatcher(root);
  if (script.empty()) {
    std::fputs(
        "Expected a readable dispatch.mjs under an absolute "
        "TERN_BAZEL_ROOT. Run 'banda tern' for setup.\n",
        stderr);
    return blaze_exit_code::LOCAL_ENVIRONMENTAL_ERROR;
  }
  std::string node = Which("node");
  if (node.empty() || node.front() != '/') {
    std::fputs("Add Node.js 22+ to PATH using an absolute directory.\n",
               stderr);
    return blaze_exit_code::LOCAL_ENVIRONMENTAL_ERROR;
  }
  std::string self = GetSelfPath(argv[0]);
  std::vector<char*> args = {node.data(), script.data(), self.data()};
  args.insert(args.end(), argv + 2, argv + argc);
  args.push_back(nullptr);
  execv(node.c_str(), args.data());
  std::perror("banda tern: cannot execute node");
  return blaze_exit_code::LOCAL_ENVIRONMENTAL_ERROR;
#endif
}

}  // namespace blaze
