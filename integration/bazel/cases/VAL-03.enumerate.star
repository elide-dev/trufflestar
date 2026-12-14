# bazel value [[(-1, "a"), (0, "b")], [(2147483647, "x"), (-2147483648, "y")], [(0, "k")], "tuple"]
capture([enumerate(list = ["a", "b"], start = -1), enumerate(("x", "y"), 2147483647), enumerate({"k": None}), type(enumerate([1])[0])])
