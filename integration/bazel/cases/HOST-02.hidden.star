# bazel error 'repo_name' is not allowed on invalid Label @@[unknown repo 'missing' requested from @@tools+]//pkg:item
load(":defs.bzl", "HIDDEN")
capture(check_label("HIDDEN", HIDDEN))
