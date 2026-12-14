# bazel value [1, 0, 0, 0, 0, 0, 0]
load(":defs.bzl", "mutate")
xs = []
others = [[], list(), list(xs), xs * 2, xs + [], sorted(xs)]
mutate(xs)
capture([len(xs)] + [len(x) for x in others])
