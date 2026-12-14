# bazel value [1, "library+", False]
load(":defs.bzl", "MAPPED", "EXTERNAL")
table = {k: v for k, v in [[MAPPED, MAPPED], [EXTERNAL, EXTERNAL]]}
capture([len(table), check_label("EXTERNAL", table[MAPPED]), CALLER_MAPPED in table])
