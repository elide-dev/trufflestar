# bazel error getattr() got named argument for positional-only parameter 'default'
capture(getattr([], "a", default=1))
