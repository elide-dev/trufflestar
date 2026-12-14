# bazel error function 'lambda' called recursively
f = lambda: f()
capture(f())
