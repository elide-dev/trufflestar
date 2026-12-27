#include "src/main/cpp/banda_tern.h"

#ifndef _WIN32
#include <strings.h>
#include <sys/stat.h>
#include <unistd.h>

#include <cstdlib>
#include <string>
#include <string_view>
#include <vector>

#include "src/main/cpp/blaze_util_platform.h"
#include "src/main/cpp/option_processor.h"
#endif

namespace blaze {
#ifndef _WIN32
namespace {

constexpr char kActive[] = "BANDA_TERN_ACTIVE";

bool InTern() {
  const char* program = std::getenv("TERM_PROGRAM");
  // An editor or another terminal may inherit a parent pane's environment.
  if (program && *program) return strcasecmp(program, "tern") == 0;
  return !GetEnv("TERN_PANE").empty();
}

bool CanRender(const CommandLine& line) {
  const auto& command = line.command;
  if (command == "build" || command == "test" || command == "coverage" ||
      command == "run")
    return true;
  if (command != "query" && command != "cquery") return false;

  // Leave machine-readable formats and redirected query results to Bazel.
  const auto& args = line.command_args;
  for (size_t i = 0; i < args.size(); ++i) {
    const std::string_view arg = args[i];
    if (arg == "--") break;
    if (arg.empty() || arg.front() != '-') continue;
    const auto key = arg.substr(0, arg.find('='));
    if (key == "--output_file" || key == "--null" ||
        key == "--line_terminator_null")
      return false;
    if (key != "--output") continue;
    if (arg == key && i + 1 == args.size()) return false;
    const std::string_view format =
        arg == key ? std::string_view(args[++i]) : arg.substr(key.size() + 1);
    if (format != "label" && format != "label_kind" &&
        !(command == "query" && format == "package"))
      return false;
  }
  return true;
}

}  // namespace
#endif

void MaybeDispatchTern(int argc, const char* const* argv,
                       const std::string& self_path,
                       const OptionProcessor& options) {
#ifndef _WIN32
  // The dashboard starts this very executable. Its passthrough mode can
  // inherit all three TTYs. Consume the guard before Bazel captures client_env.
  if (std::getenv(kActive)) {
    unsetenv(kActive);
    return;
  }
  if (argc < 2 || !InTern() || GetEnv("TERN_TSP") == "0" ||
      !isatty(STDIN_FILENO) || !isatty(STDOUT_FILENO) ||
      !isatty(STDERR_FILENO) || !GetEnv("STY").empty() ||
      !GetEnv("ZELLIJ").empty())
    return;
  const auto foreground = tcgetpgrp(STDIN_FILENO);
  if (foreground > 0 && foreground != getpgrp()) return;

  // Split without loading rc files or starting a server. Bazel normalizes
  // two-argument startup options, including ones the plugin doesn't know.
  std::string error;
  auto line = options.SplitCommandLine({argv, argv + argc}, &error);
  if (!line || !CanRender(*line)) return;
  const auto node = Which("node");
  if (node.empty() || node.front() != '/') return;
  const auto root = GetEnv("TERN_BAZEL_ROOT");
  std::vector<std::string> args;
  if (!root.empty()) {
    if (root.front() != '/') return;
    const auto script = root + "/dispatch.mjs";
    struct stat st;
    if (stat(script.c_str(), &st) || !S_ISREG(st.st_mode) ||
        access(script.c_str(), R_OK))
      return;
    args = {node, script, self_path};
  } else {
    // The plugin only sets TERN_BAZEL_ROOT in zsh. Other shells may have
    // the project's standalone helper installed on PATH.
    const auto helper = Which("tern-bazel");
    if (helper.empty() || helper.front() != '/') return;
    args = {helper, "--bazel", self_path, "--"};
  }
  args.insert(args.end(), line->startup_args.begin(), line->startup_args.end());
  args.push_back(line->command);
  args.insert(args.end(), line->command_args.begin(), line->command_args.end());
  std::vector<char*> dispatch;
  for (auto& arg : args) dispatch.push_back(arg.data());
  dispatch.push_back(nullptr);
  if (setenv(kActive, "1", 1) != 0) return;
  execv(dispatch.front(), dispatch.data());
  // execv failed before any command ran. Never fail a build for a missing UI.
  unsetenv(kActive);
#endif
}

}  // namespace blaze
