# bazel value ["one"]
# gap error unsupported method list.append
xs = []
xs.append("one")
capture(xs)
