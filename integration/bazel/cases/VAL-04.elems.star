# bazel value [["a", "b", "c"], [], "a:b:c", ["a", "b", "c", "d"]]
xs = "abc".elems()
ys = list(xs)
ys.append("d")
capture([xs, "".elems(), ":".join(xs), ys])
