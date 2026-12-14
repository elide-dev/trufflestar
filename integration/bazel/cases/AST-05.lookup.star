# bazel value [["x", "y"], True, False, False, True, None, "ABC", ["append", "clear", "extend", "index", "insert", "pop", "remove"], []]
lookup = getattr
present = hasattr
names = dir
xs = []
add = lookup(xs, "append")
add("x")
lookup({}, "missing", xs).append("y")
methods = names(xs)
methods.clear()
capture([xs, present(xs,"append"), present(xs,"getClass"), present({"a": 1},"a"), present("abc","upper"), lookup(1,"x",None), lookup("abc","upper")(), names(xs), names(())])
