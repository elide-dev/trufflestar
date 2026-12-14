# bazel error got unexpected field 'unknown' in call to instantiate provider Info
load(":defs.bzl", "Info")
capture(Info(unknown = True))
