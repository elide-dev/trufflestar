# bazel value [+inf, -inf, nan, True, True, True]
capture([float("+Infinity"), float("-inf"), float("nan"), float("nan") == float("nan"), float("nan") > float("+inf"), bool(float("nan"))])
