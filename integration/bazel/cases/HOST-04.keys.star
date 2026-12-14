# bazel value [1, 2, 3]
load(":defs.bzl", "BOX", "META", "Info", "FILES", "echo")
table = {Info: 1, META: 2, FILES: 3}
capture([table[BOX.create], table[BOX.meta], table[echo(FILES)]])
