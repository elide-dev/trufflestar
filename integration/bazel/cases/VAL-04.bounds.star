# bazel value [True, False, True, 3, 2, 3, 1, 1, 1]
capture(["abc".startswith("b", -2, 2), "abc".endswith("bc", None, -1), "abc".endswith("", 2, 1), "abc".find("", 9), "abc".rfind("", 2, 1), "abab".index("b", -2), "abab".rindex("b", 0, -1), "aaaa".count("aa", 1, 4), "abc".count("", 3, 1)])
