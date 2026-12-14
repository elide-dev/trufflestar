# bazel value ["aa", "bb", "c", "d"]
# dialect script
capture(sorted(["c", "aa", "d", "bb"], key = lambda s: -len(s)))
