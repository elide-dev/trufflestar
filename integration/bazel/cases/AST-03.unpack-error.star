# bazel error too few values to unpack (got 1, want 2)
capture([i for i in [1] for [j, k] in [[1]]])
