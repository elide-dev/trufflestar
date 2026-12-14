# bazel value [2, {"xs": ["extra"], "pair": (None, 7)}, ["extra"]]
load(":defs.bzl", "echo", "count", "mutate_box")
box = {"xs": ["old"]}
alias = echo(box)
child = []
box.update({"xs": child, "pair": (None, 7)})
mutate_box(alias)
capture([count(box), alias, child])
