# bazel value [["ab", "cd", "x", "y"], ["2", "10"], [1, 2, 3]]
capture([sorted(["ab", "x", "cd", "y"], key = len, reverse = True), sorted(["10", "2"], int), sorted((3, 1, 2), key = None)])
