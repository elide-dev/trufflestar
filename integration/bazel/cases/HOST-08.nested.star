# bazel value [range(11, -3, -2), True, 1000000, "range(0, 3)", range(4, 4, -3)]
load(":defs.bzl", "echo")
r = echo({"r": [range(11, -3, -2)]})["r"][0]
capture([r, r == range(11, -2, -2), len(echo(range(1000000))), repr(echo(range(3))), echo(range(4, 4, -3))])
