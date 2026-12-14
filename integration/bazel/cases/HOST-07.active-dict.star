# bazel error dict value is temporarily immutable due to active for-loop iteration
load(":defs.bzl", "insert")
d = {"key": True}
capture({key: insert(d) for key in d})
