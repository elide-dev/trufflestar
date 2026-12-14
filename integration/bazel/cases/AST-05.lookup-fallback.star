# bazel value ["pkg", "guest", None, True]
# dialect script
load(":defs.bzl", "BOX")
def fallback():
    return "guest"
capture([getattr(BOX.data, "name", fallback), getattr(BOX, "absent", fallback)(), getattr(BOX, "absent", None), hasattr(BOX, "meta")])
