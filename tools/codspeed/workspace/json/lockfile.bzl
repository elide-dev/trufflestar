"""Decode dependency metadata and visit the nested results."""

def manifest():
    records = ",".join([
        '{"module":"lib%d","version":%d,"artifacts":["lib.jar","lib-sources.jar"],"active":true}' % (i, i)
        for i in range(2000)
    ])
    data = json.decode('{"dependencies":[' + records + "]}")
    modules = data["dependencies"]
    artifacts = [jar for dep in modules if dep["active"] for jar in dep["artifacts"]]
    if modules[-1]["module"] != "lib1999" or modules[-1]["version"] != 1999:
        fail("unexpected dependency metadata")
    native.filegroup(name = "json_" + str(len(artifacts)), srcs = [])
