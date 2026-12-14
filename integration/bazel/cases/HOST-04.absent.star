# bazel error 'depset' value has no field or method 'missing'
load(":defs.bzl", "FILES")
capture(FILES.missing)
