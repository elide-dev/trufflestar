# bazel value [True, "@@//pkg:item", "@@library+//pkg:item", "Label(\"@@library+//pkg:item\")", "[Label(\"//pkg:item\")]"]
load(":defs.bzl", "ITEM", "MAPPED")
capture([bool(ITEM), str(ITEM), str(MAPPED), repr(MAPPED), repr([ITEM])])
