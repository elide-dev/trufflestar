# bazel value [2, ["guest", "extra"], ["guest", "extra"]]
load(":defs.bzl", "make_box", "mutate_struct", "count")
xs = []
box = make_box(xs)
xs.append("guest")
mutate_struct(box)
capture([count(box.xs), xs, box.xs])
