# bazel value ["one", "extra"]
load(":defs.bzl", "insert", "apply")
d = {"x": "one"}
get = d.get
insert(d)
capture([apply(get, "x"), "extra" if get("new") else "missing"])
