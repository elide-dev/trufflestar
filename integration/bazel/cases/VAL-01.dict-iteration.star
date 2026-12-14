# bazel error dict value is temporarily immutable due to active for-loop iteration
d = {"x": 1}
alias = d
capture([alias.update(x = 2) for k in d])
