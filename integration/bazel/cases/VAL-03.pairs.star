# bazel value [{"a": 4, "b": 2, "c": 5}, {"x": ["new"], "y": 1}, {"pairs": 7}, {1: "last"}, {0: 1}]
create = dict
xs = []
a = create([("a", 1), ["b", 2], ("a", 3)], a=4, c=5)
b = create(zip(["x", "y"], [xs, 1]))
xs.append("new")
capture([a, b, dict(pairs=7), dict([(1,"first"), (1.0,"last")]), dict([range(2)])])
