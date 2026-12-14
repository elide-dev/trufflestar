# bazel error list value is temporarily immutable due to active for-loop iteration
xs = ["one"]
box = [xs]
capture([box[0].append(x) for x in xs])
