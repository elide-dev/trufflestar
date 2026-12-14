# bazel value [4, 5, 8, 10]
# gap error unsupported syntax in BUILD scope: ListComp
capture([i * j for i in [1, 2] for j in [4, 5]])
