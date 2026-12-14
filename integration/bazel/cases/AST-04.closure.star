# bazel value [16, 19, 12, 31, 32]
# dialect script
x = 10
factory = lambda y: lambda z, offset = x: y + z + offset
add = factory(5)
functions = [lambda i=i: i + 30 for i in [1, 2]]
capture([add(1), add(4), factory(3)(2, 7), functions[0](), functions[1]()])
