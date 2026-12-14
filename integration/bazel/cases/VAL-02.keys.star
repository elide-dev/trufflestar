# bazel value ["int", "float", None, 4, {1.0: 2}]
capture([{1: "int"}[float(1)], {float(1): "float"}[1], {float("-0"): None}[0], {(float(1),): 4}[(1,)], {float(1): 1} | {1: 2}])
