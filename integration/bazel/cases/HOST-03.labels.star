# bazel value [7, "library+", 1]
load(":defs.bzl", "MAPPED", "EXTERNAL", "PAIR", "count")
table = {(MAPPED, PAIR): 7}
capture([table[EXTERNAL, ("one", "two")], check_label("MAPPED", table.keys()[0][0]), count(table)])
