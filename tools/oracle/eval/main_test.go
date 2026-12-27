package main

import (
	"crypto/sha256"
	"fmt"
	"strings"
	"testing"
	"testing/fstest"
)

func TestInventoryCoverage(t *testing.T) {
	rows := strings.Split(strings.TrimSpace(inventory), "\n")[1:]
	var success, failures int
	for _, row := range rows {
		fields := strings.Split(row, "\t")
		if len(fields) != 5 {
			t.Fatalf("expected five fields in %q", row)
		}
		switch {
		case fields[4] == "ok":
			success++
		case strings.HasPrefix(fields[4], "\""):
			failures++
		}
	}
	if len(rows) != 94 || success != 12 || failures != 24 {
		t.Fatalf("inventory contains %d chunks, %d successes and %d expected failures", len(rows), success, failures)
	}
}

func TestRejectInventoryDrift(t *testing.T) {
	const path = "starlark/testdata/example.star"
	const id = "eval/" + path + ":1"
	const source = "fail(1) ### \"fail: 1\""
	const header = "case\thost\tdialect\tgo-error\tguest\n"
	const row = id + "\tnone\tdefault\tfail: 1\t\"fail: 1\"\n"
	baseline := fmt.Sprintf("%s\t%x\ttrue\ttrue\ttrue\n", id, sha256.Sum256([]byte(source)))
	root := fstest.MapFS{path: {Data: []byte(source)}}
	fixtures, err := readFixtures(root, baseline, header+row)
	if err != nil || len(fixtures) != 1 {
		t.Fatalf("valid inventory: %v, %v", fixtures, err)
	}
	f := fixtures[0]
	if _, err := f.run(); err != nil {
		t.Fatal(err)
	}
	f.line++
	if _, err := f.run(); err == nil {
		t.Fatal("accepted wrong error line")
	}
	for _, invalid := range []string{
		"",
		row + row,
		strings.Replace(row, "default", "set", 1),
		strings.Replace(row, "fail: 1", "other", 1),
		strings.Replace(row, "none", "", 1),
		strings.Replace(row, "\"fail: 1\"", "ok", 1),
	} {
		if _, err := readFixtures(root, baseline, header+invalid); err == nil || !strings.Contains(err.Error(), id) {
			t.Errorf("expected mismatch ID for %q, got %v", invalid, err)
		}
	}
	root[path].Data = []byte("pass")
	if _, err := readFixtures(root, baseline, header+row); err == nil || !strings.Contains(err.Error(), id) {
		t.Errorf("expected source drift, got %v", err)
	}
}

func TestGoLimitsAndAssertions(t *testing.T) {
	for source, expected := range map[string]string{
		"load(\"assert.star\", \"assert\")\nassert.eq(3,4)":     "assert.eq failed",
		"load(\"assert.star\", \"assert\")\nassert.true(False)": "assert.true failed",
		"x = [i for i in range(100000)]":                        "too many steps",
	} {
		f := fixture{id: "example.star", src: []byte(source), pattern: "-"}
		if _, err := f.run(); err == nil || !strings.Contains(err.Error(), expected) {
			t.Errorf("unexpected result for %q: %v", source, err)
		}
	}
}
