# bazel error too few values to unpack (got 1, want 2)
a, [b, c] = [1, [2]]
capture(a)
