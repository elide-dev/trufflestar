# bazel value [[None, "extra"], [None, "extra"], ["new", "extra"], ["new", "extra"]]
load(":defs.bzl", "mutate", "replace")
xs = []
box = {"xs": xs}
pair = replace(box, alias = xs)
mutate(pair["old"])
mutate(pair["fresh"])
capture([xs, box["alias"], box["xs"], pair["fresh"]])
