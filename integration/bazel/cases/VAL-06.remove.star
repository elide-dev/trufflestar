# bazel value [False, [], [1, ...]]
a = [0]
a.append(a)
b = [1]
b.append(b)
same = a == b
a.remove(a)
a.pop()
capture([same, a, b])
