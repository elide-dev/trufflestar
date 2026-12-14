# bazel value [[0, 2, 1, 1], 4, 3, 4, None, None, None, []]
xs = [1, 2, 1]
alias = xs
insert = xs.insert
insert(-10, 0)
insert(-1, 3)
insert(100, 4)
index = xs.index(1, -3, 99)
a = xs.pop(-3)
b = xs.pop()
c = xs.remove(1)
d = xs.insert(2, 1)
snapshot = list(xs)
cleared = alias.clear()
capture([snapshot, index, a, b, c, d, cleared, xs])
