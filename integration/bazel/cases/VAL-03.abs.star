# bazel value [123456789012345678901234567890, 3.5, 0.0, [0, 1, -2, -3], "builtin_function_or_method", "<built-in function abs>"]
positive = abs
capture([positive(-123456789012345678901234567890), positive(-3.5), positive(-0.0), sorted([-3, 1, -2, 0], key=positive), type(positive), repr(positive)])
