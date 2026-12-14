# bazel value ["abcdef", "", "fedcba", "ace", "ec", "", "fedcba", "a", "f", "z"]
s = "abcdef"
capture([s[None:None:None], s[5:2], s[::-1], s[::2], s[4:0:-2], s[:-1:-1], s[100:-100:-1], s[::2147483647], s[::-2147483648], "📘z"[2:]])
