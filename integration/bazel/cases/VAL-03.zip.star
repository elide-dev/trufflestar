# bazel value [[], [(1,), (2,)], [(1, "a", 0)], [], "tuple"]
capture([zip(), zip([1, 2]), zip([1, 2], ("a",), range(4)), zip([], [1]), type(zip([1])[0])])
