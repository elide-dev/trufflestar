# bazel value [+inf, -inf, nan]
capture([1e308 * 1e308, -1e308 * 1e308, 1e308 * 1e308 - 1e308 * 1e308])
