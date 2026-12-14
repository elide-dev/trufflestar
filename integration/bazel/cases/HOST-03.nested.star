# bazel value [("one", "two"), (["extra"], ("two", "one")), {("one", "two"): (None,)}]
load(":defs.bzl", "PAIR", "mutate")
xs = []
nested = (xs, PAIR[::-1])
mutate(nested[0])
capture([PAIR, nested, {PAIR: (None,)}])
