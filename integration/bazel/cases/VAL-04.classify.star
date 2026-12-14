# bazel value [True, False, False, True, False, True, True, False, True, False, False, False]
capture(["Ab".isalpha(), "a2".isalpha(), "é".isalpha(), "a2".isalnum(), "a_b".isalnum(), "٣".isdigit(), "0123".isdigit(), "-1".isdigit(), " \t\n".isspace(), " 1".isspace(), "".isspace(), "".isalpha()])
