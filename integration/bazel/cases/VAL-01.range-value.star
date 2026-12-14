# bazel value ["range", [0, 1], [0, 1, 2], []]
xs = []
xs.append(range(2))
xs.extend([range(3), range(0)])
capture([type(xs[0]), list(xs[0]), list(xs[1]), list(xs[2])])
