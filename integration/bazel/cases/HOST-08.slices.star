# bazel value [range(9, -1, -2), range(7, 17, 4), range(0, 0), range(10, 10, -1), range(0, 1000000000, 2147483647), 2000000000, 1999999999, False]
load(":defs.bzl", "echo")
big = echo(range(2000000000))
capture([range(10)[::-2], range(5, 17, 2)[1::2], range(0)[:], range(5)[1:10:-1], range(0, 2000000000, 1000000000)[::4], len(big), big[-1], "bad" in big])
