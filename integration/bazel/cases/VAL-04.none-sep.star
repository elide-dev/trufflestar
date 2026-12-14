# bazel error in call to split(), parameter 'sep' got value of type 'NoneType', want 'string'
capture("a b".split(None))
