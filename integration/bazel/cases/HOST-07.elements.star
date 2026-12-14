# bazel value [[["extra"], "extra"], {"xs": ["extra"], "new": True}]
load(":defs.bzl", "mutate", "mutate_box", "insert")
xs = [[]]
d = {"xs": []}
a = [mutate(item) for item in xs]
b = [mutate_box(d) for key in d]
mutate(xs)
insert(d)
capture([xs, d])
