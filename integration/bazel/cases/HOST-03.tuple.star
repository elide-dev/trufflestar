# bazel value "one"
# gap error unsupported Bazel value: tuple
load(":defs.bzl", "PAIR")
capture(PAIR[0])
