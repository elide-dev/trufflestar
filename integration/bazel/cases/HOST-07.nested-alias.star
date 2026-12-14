# bazel error list value is temporarily immutable due to active for-loop iteration
load(":defs.bzl", "mutate_box")
xs = ["item"]
box = {"xs": xs}
capture([mutate_box(box) for x in xs for y in xs])
