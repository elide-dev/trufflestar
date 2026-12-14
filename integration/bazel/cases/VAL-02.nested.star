# bazel value [True, True, True, False]
capture([[1, (2,)] == [float(1), (float(2),)], {1: [2]} == {float(1): [float(2)]}, (float(3),) in [(3,)], float(1) in range(3)])
