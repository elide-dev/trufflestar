# bazel value ["xy", "z", "bca", "aabc", " x "]
capture([" xy ".strip(None), "xyxyzyx".strip("xy"), "aabca".lstrip("a"), "aabca".rstrip("a"), " x ".strip("")])
