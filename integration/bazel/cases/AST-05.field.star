# bazel value ["library+", "item", "pkg"]
load(":defs.bzl", "MAPPED")
capture([MAPPED.repo_name, MAPPED.name, MAPPED.package])
