// The driver inserts the patched client's code in the two generated includes.
#include <cassert>
#include <climits>
#include <cstdlib>
#include <string>
#include <vector>

#include "src/main/cpp/util/strings.h"

using std::string;
using std::vector;

#include "classifier.inc"

// A rejected argument ends the operation without terminating the harness.
struct BadOption {
  vector<string> operator<<(const char*) const { return {"rejected"}; }
};
#define BAZEL_DIE(code) return BadOption()
static vector<string> transport(const string& command,
                                const vector<string>& command_arguments) {
  vector<string> jvm_args_vector;
#include "transport.inc"
  return jvm_args_vector;
}

int main(int argc, char** argv) {
  // Run the detector controls in separate processes.
  if (argc == 2 && string(argv[1]) == "asan") {
    volatile char* p = new char[1];
    p[argc] = '!';
    delete[] p;
    return 0;
  }
  if (argc == 2 && string(argv[1]) == "ubsan") {
    volatile int limit = INT_MAX;
    return limit + argc;
  }
  for (const auto& arg : {"-XX:+UseG1GC", "-XX:-UseCompactObjectHeaders",
                          "-XX:G1PeriodicGCInterval=60000", "-XX:+UseZGC"}) {
    assert(IsHotSpotOption(arg));
  }
  for (const auto& arg : {"-XX:+PrintGC", "-XX:ActiveProcessorCount=8",
                          "-Dflag=-XX:+UseG1GC", "-XX:+UseG1GCextra"}) {
    assert(!IsHotSpotOption(arg));
  }
  const vector<string> flags = {"-Xms4m", "-Xmx", "-Xmn1m", "-XX:+UseG1GC",
                                "-Xss1m", "-Dfoo=1"};
  vector<string> args = {"//:app", "--", "", "--", "--trufflestar-arg=hello",
                         string(65536, 'a'), "two words", "-"};
  for (const auto& flag : flags) {
    for (size_t i = 0; i <= flag.size(); ++i) {
      args.push_back(flag.substr(0, i));
    }
    assert(IsNativeImageOption(flag));
    assert(!IsNativeImageOption("x" + flag));
    for (const auto& command : {"build", "run"}) {
      assert(transport(command, {flag}) == vector<string>{"rejected"});
    }
  }
  auto result = transport("run", args);
  assert(result.size() == args.size());
  for (size_t i = 0; i < args.size(); ++i) {
    assert(result[i] == (i < 2 ? args[i] : "--trufflestar-arg=" + args[i]));
  }
}
