# bazel value [[..., "extra"], 2, "[..., \"extra\"]"]
load(":defs.bzl", "link", "mutate")
xs = []
link(xs)
mutate(xs[0])
capture([xs, len(xs[0]), repr(xs)])
