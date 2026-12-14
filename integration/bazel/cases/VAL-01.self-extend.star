# bazel value ["a", "b", "a", "b", "x", "y"]
xs = ["a", "b"]
alias = xs
xs.extend(alias)
alias.extend({"x": 1, "y": 2})
capture(xs)
