# bazel value 1
# gap error cyclic guest value
xs = [None]
xs[0] = xs
capture(len(xs))
