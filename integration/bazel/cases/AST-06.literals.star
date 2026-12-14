# bazel value [0.5, 2.0, 100.0, -0.0125, 0.0, "float", "-0.0"]
capture([.5, 2., 1.e2, -1.25E-2, 1e-999, type(1e0), repr(-0.0)])
