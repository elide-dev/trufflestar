# bazel error in call to sorted(), parameter 'key' got value of type 'bool', want 'callable or NoneType'
capture(sorted([], key = False))
