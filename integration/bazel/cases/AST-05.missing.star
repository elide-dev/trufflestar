# bazel error 'string' value has no field or method 'missing'
capture("hello".missing(fail("must not be called")))
