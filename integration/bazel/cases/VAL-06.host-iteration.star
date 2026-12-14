# bazel error list value is temporarily immutable due to active for-loop iteration
load(":defs.bzl", "mutate")
xs = []
xs.append(xs)
capture([mutate(alias) for alias in xs])
