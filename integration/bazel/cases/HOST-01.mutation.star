# bazel value 1
# gap value 0
load(":defs.bzl", "mutate")
xs = []
mutate(xs)
capture(len(xs))
