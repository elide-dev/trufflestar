# bazel error trying to mutate a frozen list value
load(":defs.bzl", "FROZEN_BOX")
capture(FROZEN_BOX.xs.append("bad"))
