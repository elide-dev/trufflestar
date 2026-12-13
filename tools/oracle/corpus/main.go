// Command corpus emits parser decisions and the exact source of each test case.
package main

import (
	"bytes"
	"encoding/base64"
	"fmt"
	"io/fs"
	"log"
	"os"
	"strings"

	"go.starlark.net/syntax"
)

func emit(root fs.FS, corpus, path string) {
	data, err := fs.ReadFile(root, path)
	if err != nil {
		log.Fatal(err)
	}
	chunks := [][]byte{data}
	if corpus != "rules_mx" {
		chunks = bytes.Split(data, []byte("\n---\n"))
	}
	var opts syntax.FileOptions
	for i, src := range chunks {
		_, err := opts.Parse(path, src, 0)
		fmt.Printf("%s\t%s:%d\t%t\t%s\n", corpus, path, i+1, err == nil, base64.StdEncoding.EncodeToString(src))
	}
}

func main() {
	log.SetFlags(0)
	if len(os.Args) != 3 {
		log.Fatal("usage: corpus STARLARK_GO_ROOT RULES_MX_ROOT")
	}
	goRoot, mxRoot := os.DirFS(os.Args[1]), os.DirFS(os.Args[2])
	files, err := fs.Glob(goRoot, "starlark/testdata/*.star")
	if err != nil || len(files) == 0 {
		log.Fatal("cannot find starlark/testdata/*.star under ", os.Args[1])
	}
	for _, path := range files {
		emit(goRoot, "eval", path)
	}
	emit(goRoot, "syntax", "syntax/testdata/errors.star")
	err = fs.WalkDir(mxRoot, ".", func(path string, entry fs.DirEntry, err error) error {
		if err != nil {
			return err
		}
		if !entry.IsDir() && (entry.Name() == "BUILD.bazel" || strings.HasSuffix(path, ".bzl")) {
			emit(mxRoot, "rules_mx", path)
		}
		return nil
	})
	if err != nil {
		log.Fatal(err)
	}
}
