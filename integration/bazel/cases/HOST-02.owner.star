# bazel value [True, False, False, True, False, "tools+", "library+"]
load(":defs.bzl", "ITEM", "LOCAL", "MAPPED", "EXTERNAL")
capture([
    ITEM == CALLER_LOCAL,
    LOCAL == CALLER_LOCAL,
    MAPPED == CALLER_MAPPED,
    MAPPED == EXTERNAL,
    ITEM == "//pkg:item",
    check_label("LOCAL", LOCAL),
    check_label("MAPPED", MAPPED),
])
