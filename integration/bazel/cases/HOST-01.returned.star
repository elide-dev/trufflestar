# bazel value [["extra", "extra"], ["extra", "extra"]]
load(":defs.bzl", "make", "mutate")
pair = make()
mutate(pair[0])
mutate(pair[1])
capture(pair)
