# bazel error list value is temporarily immutable due to active for-loop iteration
xs = [1]
capture([xs.clear() for x in xs])
