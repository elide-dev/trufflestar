# bazel value [{"a": "b"}, {False: 2, 0: 1}, {"a": 3, "b": 2}]
capture([dict([{"a": 1, "b": 2}]), dict([(False, 2), (0, 1)]), dict({"a": 1, "b": 2}, a=3)])
