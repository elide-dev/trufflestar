# bazel error in call to len(), parameter 'x' got value of type 'int', want 'iterable or string'
capture(sorted([1], key = len))
