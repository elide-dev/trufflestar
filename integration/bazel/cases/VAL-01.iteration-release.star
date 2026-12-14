# bazel value [[1, 2], [1], {"x": 1, "y": 2}]
xs = [1]
d = {"x": 1}
other = []
unused = [other.append(x) for x in xs for k in d]
xs.append(2)
d.update(y = 2)
capture([xs, other, d])
