# bazel value [0.0, 1.0, -3.0, 0.015, -3, False, "float"]
capture([float(), float(True), float(-3), float("+1.5e-2"), int(float("-3.99")), bool(float("-0")), type(float(1))])
