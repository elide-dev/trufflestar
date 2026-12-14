# bazel value {1.0: "int", -0.0: "int"}
capture({x: type(x) for x in [float(1), 1, float("-0"), 0]})
