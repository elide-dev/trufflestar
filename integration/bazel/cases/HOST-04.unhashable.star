# bazel error unhashable type: 'struct'
load(":defs.bzl", "make_box")
capture({make_box([]): 1})
