# bazel value [2, True, False, False, True, True, False]
keys = {(1, (2,)): 2}
t = tuple([1, (2,)])
capture([keys[t], t in keys, t == list(t), list(t) == t, (1, 2) < (1, 3), bool(t), bool(tuple())])
