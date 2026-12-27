"""Exercise resolved expressions on the same call targets with different frames."""

def add(x, y):
    return x + y

def maybe_unbound(assign):
    if assign:
        x = 1
    return x + 1

def _capture(x):
    read = lambda y: x + y
    x = x + 1
    return read(2)

def _record(events, value):
    events.append(value)
    return value

def _fresh(x):
    items = []
    items.append(x)
    return items

def check_expressions():
    # A previous invocation's operand types must not determine the next result.
    for x, y, expected in [
        (2147483647, 1, 2147483648),
        ("ab", "cd", "abcd"),
        ([1], [2], [1, 2]),
        (1, 0.25, 1.25),
        (9223372036854775807, 1, 9223372036854775808),
        (18446744073709551616, -1, 18446744073709551615),
    ]:
        if add(x, y) != expected:
            fail("incorrect addition", x, y)
    if [i + j for i in range(3) for j in range(2)] != [0, 1, 1, 2, 2, 3]:
        fail("stale comprehension local")
    if [i + 18446744073709551616 for i in [1, 2]] != [18446744073709551617, 18446744073709551618]:
        fail("incorrect large integer literal")
    if maybe_unbound(True) != 2 or _capture(39) != 42 or _capture(0) != 3:
        fail("stale local or closure cell")
    if [_fresh(1), _fresh(2)] != [[1], [2]]:
        fail("shared mutable literal")
    events = []
    value = _record(events, 1) + _record(events, 2)
    if value != 3 or events != [1, 2]:
        fail("operands evaluated out of order or more than once")
    total = 9223372036854775807
    total += _record(events, 3)
    if total != 9223372036854775810 or events != [1, 2, 3]:
        fail("augmented assignment changed evaluation or overflowed")
    values = [1]
    alias = values
    values += [2]
    metadata = {"name": "a"}
    shared = metadata
    metadata |= {"count": 2}
    if alias != [1, 2] or shared != {"name": "a", "count": 2}:
        fail("augmented assignment lost object identity")
    values[_record(events, 0)] += _record(events, 4)
    if alias != [5, 2] or events != [1, 2, 3, 0, 4]:
        fail("augmented index evaluated twice or out of order")
