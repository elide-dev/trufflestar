# bazel value ["first", "second", "third", "x", "y", 0, 1]
[first, (second, third)] = ["first", ["second", "third"]]
x, y = {"x": True, "y": False}
zero, one = range(2)
[] = []
capture([first, second, third, x, y, zero, one])
