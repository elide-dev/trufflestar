# bazel value ["[...]", "[[...]]", "[...]", "[[...]]", True, True, 0, [[...], [...]]]
xs = []
xs.append(xs)
capture([repr(xs), str(xs), "%r" % xs, "{}".format(xs), xs == xs, xs in xs, xs.index(xs), [xs, xs]])
