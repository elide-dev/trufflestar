# bazel error split() got unexpected keyword argument 'maxsplits' (did you mean 'maxsplit'?)
capture("a.b".split(".", maxsplits = 1))
