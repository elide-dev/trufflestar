# bazel value {"a": 2, "b": 3}
d = {}
d.update(zip(["a", "b"], [2, 3]))
capture(d)
