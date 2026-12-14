# bazel value [[1, 2, 3, 4, 5, 6], [1, 2, 3, 4, 5, 6], None, None]
xs = [1]
box = {"items": xs}
a = box["items"].append(2)
b = xs.extend((3, 4))
xs.extend(range(5, 7))
capture([xs, box["items"], a, b])
