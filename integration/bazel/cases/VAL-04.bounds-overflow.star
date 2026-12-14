# bazel error got 2147483648 for start, want value in signed 32-bit range
capture("abc".find("b", 2147483648))
