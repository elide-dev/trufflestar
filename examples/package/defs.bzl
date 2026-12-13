"""A legacy macro for grouping text files in this package."""

_SUFFIX = ".txt"

def text_files(name, stems):
    files = [stem + _SUFFIX for stem in stems]
    native.filegroup(
        name = name,
        srcs = files,
    )
