"""Exercise repeated calls to a resolved Starlark function."""

def plus(i):
    return i + 1

def emit():
    total = 0
    for i in range(50000):
        total += plus(i)
    native.filegroup(name = "hot_" + str(total), srcs = [])
