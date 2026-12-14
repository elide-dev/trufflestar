# bazel value ["{x} 7 [True, None]", "b:a:b:c"]
capture(["{{{}}} {tag} {}".format("x", [True, None], tag = 7), "{1}:{0}:{1}:{key}".format("a", "b", key = "c")])
