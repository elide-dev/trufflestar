# bazel value [[1, 2], {"a": 2, "b": 3}, [7, [1, 2], {"a": 2, "b": 3}], {("a", "b"): "ok!"}]
load(":defs.bzl", "echo")
xs = [1]
d = {"a": 1}
outer = echo([10, xs, d])
outer[0] -= 3
outer[1] += [2]
outer[-1] |= {"a": 2, "b": 3}
table = {("a", "b"): "ok"}
table["a", "b"] += "!"
capture([xs, d, echo(outer), table])
