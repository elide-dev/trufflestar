# bazel value ["([...],)", "[(...,)]", ([..., "extra"],), ([..., "extra"],)]
load(":defs.bzl", "echo", "mutate")
xs = []
t = (xs,)
xs.append(t)
a = repr(t)
b = repr(xs)
alias = echo(t)
mutate(alias[0])
capture([a, b, t, alias])
