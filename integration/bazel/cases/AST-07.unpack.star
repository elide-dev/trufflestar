# bazel value [("one", "two"), (3,), 6, "tuple", 6]
a, (b, c) = "one", ("two", 3)
t = (a, b)
s = {t: c + c}
capture([t, (c,), s[a, b], type((1,)), s.get(tuple([a, b]))])
