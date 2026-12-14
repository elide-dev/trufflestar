# bazel value ["depset", True, ["a", "b"], ["a", "b"], True]
load(":defs.bzl", "BOX", "FILES", "echo")
items = BOX.data.files.to_list
capture([type(FILES), bool(FILES), items(), echo(FILES).to_list(), check_identity("FILES", echo(FILES))])
