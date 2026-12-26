load(":train.bzl", "emit", "manifest")

emit("docs", glob(["*.txt", "*.md"]))
manifest(["lib" + str(i) for i in range(128)], ["linux", "macos", "windows"])
