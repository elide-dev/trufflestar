# bazel value ["0.125", "1.500000e+00", "FFFFFFFE", "100000000000000000000", "-0.0", "1e-05"]
capture(["%g" % float("0.125"), "%e" % float("1.5"), "%X" % float("-2.5"), "%d" % float("1e20"), str(float("-0")), "{}".format(float("1e-5"))])
