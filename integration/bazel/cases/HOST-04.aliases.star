# bazel value [1, "extra", "ok_suffix"]
load(":defs.bzl", "make_box", "mutate_struct")
xs = []
box = make_box(xs)
mutate_struct(box)
capture([len(xs), box.xs[0], box.run("ok")])
