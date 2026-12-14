# bazel error in update, dictionary update sequence element #1 is not iterable (string)
capture({}.update([("a", 1), "bc"]))
