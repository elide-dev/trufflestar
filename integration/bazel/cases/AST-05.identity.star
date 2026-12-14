# bazel value [True, False, "ok"]
load(":defs.bzl", "echo")
d = {"x": "ok"}
get = d.get
same = echo(get)
capture([get == same, d.get == same, same("x")])
