# bazel value [["create", "data", "label", "meta"], True, False, True, "pkg", ["a", "b"], "item", True, ["written"], "test_suffix"]
load(":defs.bzl", "BOX", "FILES", "ITEM", "make_box")
xs = []
b = make_box(xs)
getattr(b, "missing", xs).append("written")
capture([dir(BOX), hasattr(BOX,"data"), hasattr(BOX,"missing"), "to_list" in dir(FILES), getattr(BOX.data,"name"), getattr(FILES,"to_list")(), getattr(ITEM, "name"), check_identity("DATA",getattr(BOX,"data")), getattr(b, "xs"), getattr(b,"run")("test")])
