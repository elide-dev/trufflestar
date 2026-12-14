# bazel error 'tuple' value has no field or method 'append'
load(":defs.bzl", "PAIR", "mutate")
capture(mutate(PAIR))
