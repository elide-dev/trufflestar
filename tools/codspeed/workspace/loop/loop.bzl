"""Same comprehension count as the standalone release comparison."""

def emit():
    total = 0
    for i in range(4000):
        values = [i + j for j in range(100)]
        total += values[99]
    native.filegroup(name = "loop_" + str(total), srcs = [])
