# bazel error list value is temporarily immutable due to active for-loop iteration
# gap value [None]
load(":defs.bzl", "mutate")
xs = ["one"]
capture([mutate(xs) for x in xs])
