# bazel value ["\\q\\400", "aA0", "it\\'s", "line\\n"]
capture([r"\q\400", "\141\1010", r'it\'s', r"""line\n"""])
