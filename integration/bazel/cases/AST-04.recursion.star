# bazel error function 'lambda' called recursively
# dialect script
f = lambda: f()
capture(f())
