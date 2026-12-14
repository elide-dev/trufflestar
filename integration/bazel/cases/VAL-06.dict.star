# bazel value [2, {"self": ..., "new": True}, "{\"self\": ..., \"new\": True}"]
load(":defs.bzl", "echo", "insert")
d = {}
d["self"] = d
alias = echo(d)
insert(alias)
capture([len(d["self"]), d, repr(alias)])
