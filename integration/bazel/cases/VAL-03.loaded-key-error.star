# bazel error in call to len(), parameter 'x' got value of type 'int', want 'iterable or string'
load(":defs.bzl", "count")
capture(sorted(["a", 1], key = count))
