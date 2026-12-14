# bazel value [0.25, "float", 3, True]
load(":defs.bzl", "echo")
x = echo(float("0.25"))
d = echo({float(1): [float(3)]})
capture([x, type(x), int(d[1][0]), float("0.25") == x])
