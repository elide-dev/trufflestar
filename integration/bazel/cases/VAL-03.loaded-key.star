# bazel value [["b", "d", "aa", "cc"], "b", "aa"]
load(":defs.bzl", "count")
xs = ["aa", "b", "cc", "d"]
capture([sorted(xs, key = count), min(xs, key = count), max(xs, key = count)])
