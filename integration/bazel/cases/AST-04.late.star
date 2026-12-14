# bazel value [3, 3, 2, 3]
# dialect script
late = [lambda: i for i in (2, 3)]
early = [lambda i=i: i for i in (2, 3)]
capture([f() for f in late + early])
