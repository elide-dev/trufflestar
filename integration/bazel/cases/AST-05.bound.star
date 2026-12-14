# bazel value ["HELLO", "ok", "fallback", "builtin_function_or_method", True, False, "<built-in method upper of string value>"]
upper = "hello".upper
d = {"x": "ok"}
get = d.get
capture([upper(), get("x"), get("z", "fallback"), type(upper), upper == upper, upper == "hello".upper, repr(upper)])
