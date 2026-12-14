# bazel value [3.25, 1.5, 1.0, "float"]
load(":defs.bzl", "echo")
x = echo({1.0: (3.25, 3/2)})
capture([x[1][0], x[1][1], x.keys()[0], type(x[1][0])])
