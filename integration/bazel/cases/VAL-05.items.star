# bazel value ["tuple", (("a", 1), ("b", 2)), 7]
pairs = {"a": 1, "b": 2}.items()
capture([type(pairs[0]), tuple(pairs), {pairs[1]: 7}[("b", 2)]])
