# bazel value [["a", "b", "", ""], ["a", "b,c"], ["a,b", "c"], ["ab"], [""], ["a\r\n", "b\r"]]
capture(["a..b....".split(".."), "a,b,c".split(sep = ",", maxsplit = 1), "a,b,c".rsplit(",", 1), "ab".split("a", 0), "".split("x"), "a\r\nb\r".splitlines(True)])
