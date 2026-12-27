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

def _visit(xs):
    total = 0
    for i in xs:
        if i == 4:
            continue
        if i == 2:
            break
        total += i
    return total

def _offset(xs, events):
    return [i + 1 for i in _record(events, xs)]

def _first(xs):
    for i in xs:
        return i
    return None

def range_error():
    return [1 // (i - 2) for i in range(4)]

def mutate_iterable(xs):
    return [xs.append(i) for i in xs]

def check_expressions():
    # Reuse the same loop and comprehension with both immutable ranges and lists.
    if [_visit(range(10, -3, -2)), _visit(range(0)), _visit([1, 3, 5])] != [24, 0, 9]:
        fail("loop control or accumulation changed")
    if _first(range(2147483647)) != 0 or _first([]) != None:
        fail("loop failed to return early")
    events = []
    if _offset(range(3), events) != [1, 2, 3] or _offset([8], events) != [9]:
        fail("incorrect comprehension result")
    if events != [range(3), [8]]:
        fail("iterable expression evaluated more than once")
    if [lambda: i for i in range(3)][0]() != 2:
        fail("captured loop variable lost its cell")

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

def _arguments(x, y = 2, *args, required, **kwargs):
    return (x, y, args, required, kwargs)

def _return_none():
    pass
    return

def check_bindings():
    events = []
    pick = lambda: lambda amount = _record(events, 3): value + amount
    value = 0
    saved = pick()
    value = 4
    args = _arguments(
        _record(events, 1),
        required = _record(events, 2),
        *_record(events, (6, 7)),
        **_record(events, {"z": 8})
    )
    if events != [3, 1, 2, (6, 7), {"z": 8}] or args != (1, 6, (7,), 2, {"z": 8}):
        fail("incorrect argument order or binding", events, args)
    xs = [0]
    xs[0], (a, b) = (saved(), (1, 2))
    if xs != [7] or [x + y for x, y in [(a, b)]] != [3] or _return_none() != None:
        fail("incorrect capture, destructuring or control flow")
    seen = set([1, 2])
    alias = seen
    seen |= set([3])
    seen &= set([1, 3])
    seen ^= set([1, 4])
    seen -= set([3])
    if list(alias) != [4]:
        fail("in-place set mutation lost its alias")
