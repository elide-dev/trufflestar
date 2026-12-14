# bazel value 1
load(":defs.bzl", "mutate")
xs = []
mutate(xs)
capture(len(xs))
