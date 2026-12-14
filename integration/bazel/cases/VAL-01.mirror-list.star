# bazel value [2, [["nested", "extra"], "tail"], ["nested", "extra"]]
load(":defs.bzl", "echo", "count", "mutate")
xs = []
alias = echo(xs)
child = []
xs.append(child)
child.append("nested")
alias.append("tail")
mutate(child)
capture([count(alias), xs, alias[0]])
