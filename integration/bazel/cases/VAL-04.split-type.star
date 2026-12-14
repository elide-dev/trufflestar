# bazel error in call to split(), parameter 'maxsplit' got value of type 'NoneType', want 'int'
capture("a b".split(" ", None))
