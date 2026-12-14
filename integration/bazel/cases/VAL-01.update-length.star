# bazel error in update, item #1 has length 1, but exactly two elements are required
capture({}.update([("a", 1), ("b",)]))
