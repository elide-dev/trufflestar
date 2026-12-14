# bazel value [{"a": 7, "b": 2, "c": 3, "d": 4, "e": 5}, None, None]
d = {"a": 1}
alias = d
a = d.update({"b": 2, "a": 9}, c = 3)
b = alias.update([("d", 0), ("d", 4), ["a", 6]], a = 7, e = 5)
d.update(d)
capture([alias, a, b])
