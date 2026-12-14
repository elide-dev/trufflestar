# bazel value ["b", "a", "c"]
priority = {"a": 2, "b": 1, "c": 2}
capture(sorted(["a", "b", "c"], key=priority.get))
