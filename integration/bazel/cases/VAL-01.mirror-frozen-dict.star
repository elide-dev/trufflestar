# bazel error trying to mutate a frozen dict value
load(":defs.bzl", "FROZEN_DICT")
capture(FROZEN_DICT.update({"new": 2}))
