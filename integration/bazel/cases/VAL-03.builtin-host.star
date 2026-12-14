# bazel value [42, 96354, True, "A", <built-in function abs>]
load(":defs.bzl", "apply", "echo")
lookup = echo(getattr)
capture([apply(abs, -42), apply(hash, "abc"), lookup == getattr, lookup("a", "upper")(), abs])
