# bazel value [[7, 9], {"k": [7, 9], (1,): 9}]
xs = [0, 1]
d = {"k": xs}
d["k"][0] = 7
xs[-1] = 9
d[(1,)] = xs[-1]
capture([xs, d])
