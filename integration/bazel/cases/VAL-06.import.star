# bazel value [([..., "x"],), "x", [[...]]]
load(":defs.bzl", "make_recursive", "echo")
t = make_recursive()
t[0].append("x")
xs = []
echo(xs)
xs.append(xs)
capture([t, t[0][0][0][1], [xs]])
