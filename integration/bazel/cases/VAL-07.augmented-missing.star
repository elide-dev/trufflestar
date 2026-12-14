# bazel error key "missing" not found in dictionary
d = {}
d["missing"] += fail("must not run")
capture(d)
