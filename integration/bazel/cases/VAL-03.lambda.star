# bazel value ["aa", "bb", "c", "d"]
capture(sorted(["c", "aa", "d", "bb"], key = lambda s: -len(s)))
