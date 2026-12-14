# bazel value [[11, 21, 12, 22], [1, 2], [2, 4], [2], []]
x = [1, 2]
capture([[x for x in x for x in [x + 10, x + 20] if x > 10], x, [b for (a, b) in [[1, 2], [3, 4]]], [u for (u, u) in [[1, 2]]], [i for i in [1] for j in []]])
