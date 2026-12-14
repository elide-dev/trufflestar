# bazel value {0: 1, "x": "y", "other": [7]}
d = {}
xs = []
d.update([range(2), {"x": None, "y": None}], other = xs)
xs.append(7)
capture(d)
