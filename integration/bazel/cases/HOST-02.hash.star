# bazel value [True, False, True, "library+", "tools+"]
load(":defs.bzl", "LOCAL", "MAPPED", "EXTERNAL", "label_table", "lookup_label")
table = label_table(LOCAL)
answer = lookup_label({MAPPED: table[EXTERNAL], CALLER_MAPPED: False})
capture([
    EXTERNAL in table,
    CALLER_MAPPED in table,
    table.get(LOCAL) == MAPPED,
    check_label("MAPPED", table[LOCAL]),
    check_label("LOCAL", answer),
])
