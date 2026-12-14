# bazel error dict value is temporarily immutable due to active for-loop iteration
d = {"a": 1}
capture([d.setdefault(k, 2) for k in d])
