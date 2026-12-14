# bazel value [["x", "extra"], ["x", "extra"]]
load(":defs.bzl", "mutate", "count")
xs = ["x"]
other = ["x"]
a = [mutate(other) for x in xs]
b = [count(xs) for x in xs for y in xs]
mutate(xs)
capture([xs, other])
