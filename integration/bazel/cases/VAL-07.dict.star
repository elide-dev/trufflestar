# bazel value [[1], [1], None, ("first", 0), ["k", "empty"], [1], None, 3, None, {}]
d = {"first": 0}
alias = d
xs = d.setdefault("k", default = [])
xs.append(1)
old = alias.setdefault("k", 2)
empty = d.setdefault("empty")
first = alias.popitem()
keys = d.keys()
result = d.pop("k")
missing = d.pop("k", default = None)
fallback = d.get("k", default = 3)
clear = d.clear()
capture([xs, old, empty, first, keys, result, missing, fallback, clear, alias])
