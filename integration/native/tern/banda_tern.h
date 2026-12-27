#ifndef BANDA_TERN_H_
#define BANDA_TERN_H_

#include <optional>

namespace blaze {

// Called only for "banda tern ...". An empty result means continue with
// the ordinary client after stripping the "tern" argument.
std::optional<int> Tern(int argc, char** argv);

}  // namespace blaze
#endif
