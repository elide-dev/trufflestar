#ifndef BANDA_TERN_H_
#define BANDA_TERN_H_

#include <string>

namespace blaze {
class OptionProcessor;

// When the interactive Tern dashboard is available, replace this process with
// its dispatcher. Otherwise continue with normal Bazel startup.
void MaybeDispatchTern(int argc, const char* const* argv,
                       const std::string& self_path,
                       const OptionProcessor& options);
}  // namespace blaze

#endif
