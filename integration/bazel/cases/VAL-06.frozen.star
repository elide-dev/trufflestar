# bazel error trying to mutate a frozen list value
load(":defs.bzl", "RECURSIVE")
capture(RECURSIVE[0].clear())
