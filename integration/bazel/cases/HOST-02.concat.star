# bazel error unsupported binary operation: Label + string
load(":defs.bzl", "ITEM")
capture(ITEM + ".txt")
