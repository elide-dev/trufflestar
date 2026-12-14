# bazel value [("a", "::", "b::c"), ("a::b", "::", "c"), ("x", "", ""), ("", "", "x"), ("", "::", "")]
s = "a::b::c"
capture([s.partition("::"), s.rpartition("::"), "x".partition("."), "x".rpartition("."), "::".partition("::")])
