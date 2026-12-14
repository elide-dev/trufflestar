# bazel value [1, True, [1, ...]]
xs = [1]
xs.append(xs)
d = {1: xs}
d[1.0] = xs
capture([len(d), d[1.0][0] == 1.0, xs])
