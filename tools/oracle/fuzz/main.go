// Command fuzz generates small programs and evaluates them with the pinned Go interpreter.
package main

import (
	"encoding/base64"
	"flag"
	"fmt"
	"log"
	"math/rand/v2"
	"strconv"
	"strings"

	"go.starlark.net/starlark"
	"go.starlark.net/syntax"
)

// Bound depth, integer growth and shift counts independently of the guest's step limit.
func integer(r *rand.Rand, depth int) string {
	if depth == 0 {
		return strconv.Itoa(r.IntN(201) - 100)
	}
	left := integer(r, depth-1)
	ops := [...]string{"+", "-", "*", "^", "&", "|", "//", "%", "<<", ">>"}
	op := ops[r.IntN(len(ops))]
	var right string
	switch op {
	case "//", "%":
		right = strconv.Itoa((1 + r.IntN(31)) * (2*r.IntN(2) - 1))
	case "<<", ">>":
		right = strconv.Itoa(r.IntN(80))
	default:
		right = integer(r, depth-1)
	}
	return fmt.Sprintf("(%s %s %s)", left, op, right)
}

// Vary omitted bounds independently so reverse slices exercise the difference
// between an omitted stop and an explicit -1. The generated step is nonzero.
func slice(r *rand.Rand, start, stop, step int) string {
	bound := func(n int) string {
		if r.IntN(3) == 0 {
			return ""
		}
		return strconv.Itoa(n)
	}
	return fmt.Sprintf("[%s:%s:%s]", bound(start), bound(stop), bound(step))
}

func program(seed uint64, index int) (source, wantError string) {
	// Independent streams let a worker replay any case without evaluating its predecessors.
	r := rand.New(rand.NewPCG(seed, uint64(index)))
	x, y := integer(r, 3), integer(r, 2)
	start, stop := r.IntN(25)-12, r.IntN(25)-12
	step := (r.IntN(4) + 1) * (2*r.IntN(2) - 1)
	if index%9 == 8 {
		// Each interpreter must reject these with the same runtime error category.
		if index%2 == 0 {
			return fmt.Sprintf("result = %s // (%d - %d)", x, start, start), "division by zero"
		}
		return fmt.Sprintf("result = [%s, %s][%d]", x, y, 2+r.IntN(100)), "out of range"
	}
	switch index % 9 {
	case 0:
		source = fmt.Sprintf("x, [y, z] = [%s, [%s, ~%[1]s]]\npair = (x, y)\nd = {pair: z}\nresult = [x, y, z, x < y, d[(x, y)], pair[::-1], (x,), (), pair == [x, y]]", x, y)
	case 1:
		source = fmt.Sprintf("xs = [%s, %s, %d]\nresult = [xs[%d], sorted(xs, reverse=True), xs * %d, xs%s]", x, y, start, r.IntN(6)-3, r.IntN(5), slice(r, start, stop, step))
	case 2:
		source = fmt.Sprintf("xs = range(%d, %d, %d)\nresult = [list(xs), %d in xs, len(xs), any(xs), zip(xs, reversed(xs)), enumerate(xs, -2)]", start, stop, step, r.IntN(21)-10)
	case 3:
		source = fmt.Sprintf(`x = %s
flat = [x * %d for x in range(%d) if x %% %d != 0]
nested = [x + y for x in range(%d) if x %% 3 for y in range(x + 2) if y %% 2]
result = [flat, nested, x]`, x, start, r.IntN(25), r.IntN(5)+1, r.IntN(9))
	case 4:
		source = fmt.Sprintf(`d = {"a": %s, "b": %s}
pairs = [[i, i + %d] for i in range(%d)]
by_key = {k %% %d: v for k, v in pairs if v != 0}
alias = pairs
pairs.append([d["a"], d["b"]])
alias[-1][0] = d["b"]
pairs.extend([[], [len(pairs)]])
d.update(extra = alias)
d["b"] = len(alias)
result = [d.get("z", None), d.keys(), d.items(), d | {"a": %d}, by_key]`, x, y, step, r.IntN(20), r.IntN(4)+1, start)
	case 5:
		source = fmt.Sprintf("x = %s\nresult = [(x if x else %s), (x == 0 or x // x), (True or fail(\"dead\"))]", x, y)
	case 7:
		source = fmt.Sprintf(`def by_bucket(n):
    return n %% 3
xs = [%s, %s, %d, %d]
bucket = {i: by_bucket(i) for i in xs}
lookup = bucket.get
result = [sorted(xs, key=lambda n: by_bucket(n), reverse=True), sorted(xs, key=lookup),
          min(xs), max(*xs), int(str(xs[-1])), min(xs, key=lookup)]`, x, y, start, stop)
	case 6:
		// Keep strings ASCII so UTF-8 byte and UTF-16 code-unit indexing coincide.
		const alphabet = "aB_ ./\\\"\t\n"
		s := make([]byte, r.IntN(20)+1)
		for i := range s {
			s[i] = alphabet[r.IntN(len(alphabet))]
		}
		source = fmt.Sprintf(`s = %q
formatted = "{{{0}}}:{suffix}".format(s, suffix=%d)
percent = "%%s:%%d" %% (s, %d)
result = [s[-1], s.strip().upper(), "-".join(s.split("_")), s.replace("B", "ab"), s%s,
          formatted, percent, s.split("_", 2), s.replace("a", "b", 1), s.strip("aB ")]`, s, start, stop, slice(r, start, stop, step))
	default:
		source = fmt.Sprintf(`def total(xs, bias=%d):
    n = bias
    for x in xs:
        if x %% 3:
            n += x
    return n
def weighted(xs):
    n = 0
    for x, y in [[i, i + 1] for i in xs]:
        n += x * y
    return n
xs = range(%d, %d, %d)
result = [total(xs), total(*[xs], **{"bias": %s}), weighted(xs)]`, start, start, stop, step, x)
	}
	return source, ""
}

func main() {
	log.SetFlags(0)
	seed := flag.Uint64("seed", 20261213, "generator seed")
	start := flag.Int("start", 0, "first case index")
	count := flag.Int("cases", 512, "number of programs")
	flag.Parse()
	if flag.NArg() != 0 || *start < 0 || *start > 1_000_000_000 || *count < 1 || *count > 10_000 {
		log.Fatal("expected --start in 0..1000000000 and --cases in 1..10000")
	}
	fmt.Printf("%d %d %d\n", *seed, *start, *count)
	for offset := range *count {
		index := *start + offset
		source, wantError := program(*seed, index)
		thread := &starlark.Thread{Name: "fuzz"}
		thread.SetMaxExecutionSteps(10_000)
		globals, err := starlark.ExecFileOptions(&syntax.FileOptions{}, thread, "case.star", source, nil)
		expected := ""
		if runtimeError, ok := err.(*starlark.EvalError); ok && wantError != "" && strings.Contains(runtimeError.Error(), wantError) {
			expected = "!" + wantError
		} else if err != nil || wantError != "" {
			log.Fatalf("Unexpected Go result (error %v, expected error fragment %q)\nReplay with tools/fuzz/check --seed %d --start %d --cases 1\n%s", err, wantError, *seed, index, source)
		} else {
			expected = globals["result"].String()
		}
		fmt.Printf("%s\t%s\n", base64.StdEncoding.EncodeToString([]byte(source)), expected)
	}
}
