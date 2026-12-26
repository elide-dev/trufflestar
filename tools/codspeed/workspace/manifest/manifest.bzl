"""Group platform artifacts into a deterministic index."""

def manifest(count, platforms):
    paths = {}
    for i in range(count):
        for platform in platforms:
            paths[platform + "/lib" + str(i) + ".jar"] = i
    ordered = sorted(paths.keys())
    if len(ordered) != count * len(platforms) or ordered[0] != "linux/lib0.jar":
        fail("incomplete index")
    native.filegroup(name = "manifest_" + str(len(ordered)) + "_" + str(paths[ordered[-1]]), srcs = [])
