# bazel error trying to mutate a frozen list value
load(":defs.bzl", "FROZEN_BOX", "mutate_struct")
capture(mutate_struct(FROZEN_BOX))
