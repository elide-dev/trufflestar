# bazel value ["{\"xs\": [...]}", "[{\"xs\": ...}]", {"xs": [...]}, [{"xs": ...}]]
xs = []
d = {"xs": xs}
xs.append(d)
capture([repr(d), repr(xs), d, xs])
