# bazel value ["foo  bar", "prefix", "a\\\nb"]
capture(["""foo\
  bar""", "pre\
fix", """a\\
b"""])
