"""Decode dependency metadata and visit the nested results."""

def _document():
    records = ",".join([
        '{"module":"lib%d","version":%d,"artifacts":["lib.jar","lib-sources.jar"],"active":true}' % (i, i)
        for i in range(2000)
    ])
    return '{"dependencies":[' + records + "]}"

def manifest():
    data = json.decode(_document())
    modules = data["dependencies"]
    artifacts = [jar for dep in modules if dep["active"] for jar in dep["artifacts"]]
    if modules[-1]["module"] != "lib1999" or modules[-1]["version"] != 1999:
        fail("unexpected dependency metadata")
    native.filegroup(name = "json_" + str(len(artifacts)), srcs = [])

def repeated():
    """Amortize process and query startup across 64 decodes of the same manifest."""
    document = _document()
    total = 0
    for i in range(64):
        modules = json.decode(document)["dependencies"]
        if len(modules) != 2000 or not modules[i]["active"] or modules[i]["module"] != "lib%d" % i:
            fail("unexpected dependency metadata")
        total += modules[i]["version"] + len(modules[i]["artifacts"])
    native.filegroup(name = "checked_" + str(total), srcs = [])
