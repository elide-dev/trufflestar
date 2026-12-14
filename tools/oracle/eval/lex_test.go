package main

import (
	"go.starlark.net/syntax"
	"testing"
)

// LEX-01 compares the Java guest with stock Bazel. Keep the other side of
// these intentional dialect differences pinned to the actual Go parser.
func TestGoLexicalDialect(t *testing.T) {
	for _, tc := range []struct {
		source   string
		accepted bool
	}{
		{"eπ = 2", true},
		{"K = 2", true},
		{"x = b'abc'", true},
		{"x = '\\x41'", true},
		{"x = '\\u1234'", true},
		{"x = '\\377'", false},
		{"x = '\\q'", false},
		{"x = r'\\q'", true},
		{"x = 'x' 'y'", false},
	} {
		var options syntax.FileOptions
		if _, err := options.Parse("example.star", tc.source, 0); (err == nil) != tc.accepted {
			t.Errorf("%q: expected accepted=%t, got %v", tc.source, tc.accepted, err)
		}
	}
}
