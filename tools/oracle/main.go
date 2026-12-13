// Command oracle records filegroup calls under the default starlark-go dialect.
package main

import (
	"fmt"
	"os"
	"path/filepath"

	"go.starlark.net/starlark"
	"go.starlark.net/starlarkstruct"
)

func filegroup(_ *starlark.Thread, fn *starlark.Builtin, args starlark.Tuple, kwargs []starlark.Tuple) (starlark.Value, error) {
	if len(args) != 0 {
		return nil, fmt.Errorf("filegroup requires keyword arguments")
	}
	var name string
	var srcs *starlark.List
	if err := starlark.UnpackArgs(fn.Name(), args, kwargs, "name", &name, "srcs", &srcs); err != nil {
		return nil, err
	}
	for i := range srcs.Len() {
		if _, ok := starlark.AsString(srcs.Index(i)); !ok {
			return nil, fmt.Errorf("filegroup: srcs[%d] must be a string", i)
		}
	}
	fmt.Printf("filegroup(name = %s, srcs = %s)\n", starlark.String(name), srcs)
	return starlark.None, nil
}

func run(entry string, files []string) error {
	rules := starlark.StringDict{"filegroup": starlark.NewBuiltin("filegroup", filegroup)}
	predeclared := starlark.StringDict{"native": starlarkstruct.FromStringDict(starlarkstruct.Default, rules)}
	modules := make(map[string]starlark.StringDict)
	thread := &starlark.Thread{Name: "oracle"}
	for _, file := range files {
		label := ":" + filepath.Base(file)
		if filepath.Ext(file) != ".bzl" || modules[label] != nil {
			return fmt.Errorf("expected a unique .bzl module, got %q", file)
		}
		globals, err := starlark.ExecFile(thread, file, nil, predeclared)
		if err != nil {
			return err
		}
		modules[label] = globals
	}
	thread.Load = func(_ *starlark.Thread, label string) (starlark.StringDict, error) {
		if globals, ok := modules[label]; ok {
			return globals, nil
		}
		return nil, fmt.Errorf("no module supplied for %q", label)
	}
	_, err := starlark.ExecFile(thread, entry, nil, rules)
	return err
}

func main() {
	if len(os.Args) < 2 || (os.Args[1] == "--package" && len(os.Args) != 4) {
		fmt.Fprintln(os.Stderr, "usage: oracle BUILD.bazel [defs.bzl ...] | --package WORKSPACE PACKAGE")
		os.Exit(2)
	}
	var err error
	if os.Args[1] == "--package" {
		err = runPackage(os.Args[2], os.Args[3])
	} else {
		err = run(os.Args[1], os.Args[2:])
	}
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
}
