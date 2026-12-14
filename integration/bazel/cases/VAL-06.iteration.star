# bazel error list value is temporarily immutable due to active for-loop iteration
xs = []
xs.append(xs)
capture([alias.append(1) for alias in xs])
