# bazel value {"a": "a", "b": "b"}
# gap error unsupported syntax in BUILD scope: DictComp
capture({s: s for s in ["a", "b"]})
