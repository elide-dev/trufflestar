# bazel value "hello_suffix"
load(":defs.bzl", "emit")
capture(emit("hello"))
