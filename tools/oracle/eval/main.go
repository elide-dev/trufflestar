// Command eval checks the complete eval inventory and sends reviewed chunks
// with Go's assertion counts and expected guest outcomes to Fixtures.java.
package main

import (
	"bytes"
	"crypto/sha256"
	_ "embed"
	"encoding/base64"
	"fmt"
	"io/fs"
	"log"
	"os"
	"regexp"
	"strconv"
	"strings"

	"go.starlark.net/starlark"
	"go.starlark.net/starlarkstruct"
	"go.starlark.net/syntax"
)

//go:embed inventory.tsv
var inventory string

var option = regexp.MustCompile("option:([a-z]+)")

type fixture struct {
	id, host, dialect, pattern, guest string
	src                               []byte
	line                              int
}

func (f *fixture) validate() error {
	var flags []string
	for _, m := range option.FindAllSubmatch(f.src, -1) {
		flags = append(flags, string(m[1]))
	}
	if len(flags) == 0 {
		flags = []string{"default"}
	}
	if strings.Join(flags, ",") != f.dialect || f.host == "" {
		return fmt.Errorf("check host and dialect fields (flags %v)", flags)
	}

	// Upstream testdata uses one ### followed by a Go string literal per failing chunk.
	expected := "-"
	for n, line := range strings.Split(string(f.src), "\n") {
		if _, quoted, found := strings.Cut(line, "### "); found {
			pattern, err := strconv.Unquote(strings.TrimSpace(quoted))
			if err != nil || expected != "-" {
				return fmt.Errorf("invalid error marker on line %d", n+1)
			}
			if _, err := regexp.Compile(pattern); err != nil {
				return err
			}
			expected = pattern
			f.line = n + 1
		}
	}
	if f.pattern != expected {
		return fmt.Errorf("expected upstream pattern %q, found %q", expected, f.pattern)
	}
	if reason, ok := strings.CutPrefix(f.guest, "skip "); ok && strings.TrimSpace(reason) != "" {
		return nil
	}
	if f.dialect != "default" || (f.host != "none" && f.host != "assert") {
		return fmt.Errorf("unsupported host or dialect for execution")
	}
	if f.pattern == "-" && f.guest == "ok" {
		return nil
	}
	if message, err := strconv.Unquote(f.guest); err == nil && message != "" && f.pattern != "-" {
		f.guest = fmt.Sprintf("error %d %s", f.line, message)
		return nil
	}
	return fmt.Errorf("guest expectation %q inconsistent with Go outcome", f.guest)
}

// Match the exact one-based chunk IDs and source digests used by tools/corpus.
func readFixtures(root fs.FS, baseline, table string) ([]fixture, error) {
	hashes := map[string]string{}
	for line := range strings.SplitSeq(baseline, "\n") {
		if strings.HasPrefix(line, "eval/") {
			parts := strings.Split(line, "\t")
			if len(parts) != 5 || hashes[parts[0]] != "" {
				return nil, fmt.Errorf("invalid baseline row %s", line)
			}
			hashes[parts[0]] = parts[1]
		}
	}
	rows := strings.Split(strings.TrimSuffix(table, "\n"), "\n")
	if rows[0] != "case\thost\tdialect\tgo-error\tguest" {
		return nil, fmt.Errorf("invalid inventory header")
	}
	rows = rows[1:]
	paths, err := fs.Glob(root, "starlark/testdata/*.star")
	if err != nil {
		return nil, err
	}
	var all []fixture
	for _, p := range paths {
		source, err := fs.ReadFile(root, p)
		if err != nil {
			return nil, err
		}
		for i, src := range bytes.Split(source, []byte("\n---\n")) {
			id := fmt.Sprintf("eval/%s:%d", p, i+1)
			if fmt.Sprintf("%x", sha256.Sum256(src)) != hashes[id] {
				return nil, fmt.Errorf("%s: source differs from baseline", id)
			}
			delete(hashes, id)
			if len(rows) == 0 {
				return nil, fmt.Errorf("%s: missing inventory row", id)
			}
			row := strings.Split(rows[0], "\t")
			if len(row) != 5 || row[0] != id {
				return nil, fmt.Errorf("%s: unexpected inventory row %q", id, rows[0])
			}
			rows = rows[1:]
			f := fixture{id: id, src: src, host: row[1], dialect: row[2], pattern: row[3], guest: row[4]}
			if err := f.validate(); err != nil {
				return nil, fmt.Errorf("%s: %w", id, err)
			}
			all = append(all, f)
		}
	}
	if len(rows) > 0 || len(hashes) > 0 {
		return nil, fmt.Errorf("unmatched inventory %v or baseline %v", rows, hashes)
	}
	return all, nil
}

// Only expose the two assertion operations used by the executable subset.
func (f fixture) run() (int, error) {
	count := 0
	check := func(_ *starlark.Thread, b *starlark.Builtin, args starlark.Tuple, kwargs []starlark.Tuple) (starlark.Value, error) {
		var ok bool
		if b.Name() == "eq" && len(args) == 2 {
			equal, err := starlark.Equal(args[0], args[1])
			if err != nil {
				return nil, err
			}
			ok = equal
		} else if b.Name() == "true" && len(args) == 1 {
			ok = args[0] == starlark.True
		}
		if !ok || len(kwargs) != 0 {
			return nil, fmt.Errorf("assert.%s failed: %s", b.Name(), args)
		}
		count++
		return starlark.None, nil
	}
	thread := &starlark.Thread{Name: f.id, Load: func(_ *starlark.Thread, module string) (starlark.StringDict, error) {
		if module != "assert.star" {
			return nil, fmt.Errorf("unexpected load: %s", module)
		}
		assert := &starlarkstruct.Module{Name: "assert", Members: starlark.StringDict{
			"eq": starlark.NewBuiltin("eq", check), "true": starlark.NewBuiltin("true", check),
		}}
		return starlark.StringDict{"assert": assert}, nil
	}}
	thread.SetMaxExecutionSteps(10000)
	_, err := starlark.ExecFileOptions(&syntax.FileOptions{}, thread, f.id, f.src, nil)
	if f.pattern == "-" {
		if err == nil && f.host == "assert" && count == 0 {
			return 0, fmt.Errorf("no assertions ran")
		}
		return count, err
	}
	if e, ok := err.(*starlark.EvalError); ok && regexp.MustCompile(f.pattern).MatchString(e.Msg) {
		for i := range e.CallStack {
			pos := e.CallStack.At(i).Pos
			if pos.Filename() == f.id {
				if int(pos.Line) == f.line {
					return count, nil
				}
				return 0, fmt.Errorf("expected error at line %d, got line %d: %s", f.line, pos.Line, e.Msg)
			}
		}
	}
	return 0, fmt.Errorf("expected Go error %q at line %d, got %v", f.pattern, f.line, err)
}

func main() {
	log.SetFlags(0)
	if len(os.Args) != 2 {
		log.Fatal("usage: eval STARLARK_GO_ROOT")
	}
	baseline, err := os.ReadFile("../corpus/baseline.tsv")
	if err != nil {
		log.Fatal(err)
	}
	all, err := readFixtures(os.DirFS(os.Args[1]), string(baseline), inventory)
	if err != nil {
		log.Fatal(err)
	}
	encode := base64.StdEncoding.EncodeToString
	var selected []fixture
	for _, f := range all {
		if reason, skip := strings.CutPrefix(f.guest, "skip "); skip {
			log.Printf("SKIP %s (%s)", f.id, reason)
			continue
		}
		selected = append(selected, f)
	}
	fmt.Println(len(selected))
	for _, f := range selected {
		count, err := f.run()
		if err != nil {
			log.Fatalf("%s: %v", f.id, err)
		}
		fmt.Printf("%s\t%s\t%d\t%s\n", f.id, encode(f.src), count, encode([]byte(f.guest)))
	}
	log.Printf("Go eval: %d inventoried, %d executed, %d skipped", len(all), len(selected), len(all)-len(selected))
}
