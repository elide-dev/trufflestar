"""Exercise macro expansion, list filtering, sorting and host calls."""

def emit(prefix, files):
    choices = sorted([path for path in files if path.endswith(".txt")])
    names = []
    for i, path in enumerate(choices):
        name = prefix + "_" + str(i)
        native.filegroup(name = name, srcs = [path])
        names.append(":" + name)
    native.filegroup(name = prefix, srcs = names)

def manifest(names, platforms):
    """Build an artifact index with loops, comprehensions and dictionary calls."""
    artifacts = {}
    for name in names:
        outputs = [platform + "/" + name + ".jar" for platform in platforms]
        for output in outputs:
            artifacts[output] = True
    native.filegroup(name = "manifest", srcs = sorted(artifacts.keys()))
