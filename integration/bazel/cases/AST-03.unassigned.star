# bazel error local variable 'x' is referenced before assignment.
x = 99
capture([x for i in [1] if x == 99 for x in [0]])
