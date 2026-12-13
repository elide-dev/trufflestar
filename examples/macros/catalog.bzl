"""Package macros for a documentation catalog."""

load(":filters.bzl", "filter_docs")

def doc_group(name, paths, options = None):
    """Declare the documentation group and its numbered parts.

    Args:
      name: Name of the aggregate filegroup.
      paths: Package-relative document paths.
      options: Optional dictionary with a suffix to skip under the key "skip".
    """
    options = options or {}
    docs = filter_docs(paths, skip = options.get("skip"))
    if not docs:
        fail("empty documentation catalog")
    for i in range(len(docs)):
        native.filegroup(name = name + "_" + str(i), srcs = [docs[i]])
    native.filegroup(
        name = name,
        srcs = [":" + name + "_" + str(i) for i in range(len(docs))],
    )
