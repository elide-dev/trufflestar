# bazel value {1: 3, 0: 2}
capture({k: i for i in [1, 2, 3] for k in [i % 2] if i != 0})
