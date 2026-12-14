# bazel value [-2, 3, "10", "aa", "z"]
capture([min(7, -2, 3), max(range(4)), max("2", "10", key = int), min(["aa", "bb"], key = len), max({"a":1, "z":2})])
