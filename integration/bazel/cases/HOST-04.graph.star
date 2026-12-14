# bazel value [1, "nested", "hello", "ok_suffix"]
load(":defs.bzl", "make_box", "mutate_nested", "Info", "META")
xs = []
info = Info(files = make_box(xs))
mutate_nested(info)
merged = META + info.files
capture([len(xs), info.files.xs[0], merged.name, merged.run("ok")])
