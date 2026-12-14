# bazel value ["pkg_012", "one", "100%", True, False, True]
capture(["%s_%s" % ("pkg", "012"), "%s" % ("one",), "100%%" % (), "abc".startswith(("z", "b"), 1), "abc".endswith(()), "abc".endswith(("bc", "c"))])
