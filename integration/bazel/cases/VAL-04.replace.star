# bazel value ["!a!b!c!", "!a!bc", "xaa", "ab", "xx"]
capture(["abc".replace("", "!"), "abc".replace("", "!", 2), "aaaa".replace("aa", "x", 1), "ab".replace("a", "x", 0), "aa".replace("a", "x", -1)])
