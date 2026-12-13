package main

import (
	"fmt"
	"io/fs"
	"os"
	"path"
	"path/filepath"
	"slices"
	"strings"

	"go.starlark.net/starlark"
	"go.starlark.net/starlarkstruct"
)

// Fixture host for local packages. Only run against trusted workspaces.
func runPackage(root, pkg string) error {
	workspace := os.DirFS(root)
	rules := starlark.StringDict{
		"filegroup": starlark.NewBuiltin("filegroup", filegroup),
		"glob":      glob(os.DirFS(filepath.Join(root, pkg))),
	}
	native := starlark.StringDict{"native": starlarkstruct.FromStringDict(starlarkstruct.Default, rules)}
	loaded := make(map[string]starlark.StringDict)
	thread := &starlark.Thread{Name: "oracle"}
	thread.Load = func(t *starlark.Thread, label string) (starlark.StringDict, error) {
		if strings.HasPrefix(label, ":") {
			parent, _, _ := strings.Cut(t.CallFrame(0).Pos.Filename(), ":")
			label = parent + label
		}
		if globals, ok := loaded[label]; ok {
			if globals == nil {
				return nil, fmt.Errorf("cyclic load of %s", label)
			}
			return globals, nil
		}
		dir, file, ok := strings.Cut(label, ":")
		if !ok || !strings.HasPrefix(dir, "//") || !strings.HasSuffix(file, ".bzl") {
			return nil, fmt.Errorf("expected local module label, got %q", label)
		}
		src, err := fs.ReadFile(workspace, path.Join(dir[2:], file))
		if err != nil {
			return nil, err
		}
		loaded[label] = nil
		globals, err := starlark.ExecFile(t, label, src, native)
		loaded[label] = globals
		return globals, err
	}
	entry := buildFile(workspace, pkg)
	if entry == "" {
		return fmt.Errorf("missing BUILD file in //%s", pkg)
	}
	src, err := fs.ReadFile(workspace, path.Join(pkg, entry))
	if err != nil {
		return err
	}
	_, err = starlark.ExecFile(thread, "//"+pkg+":"+entry, src, rules)
	return err
}

func buildFile(root fs.FS, dir string) string {
	for _, name := range []string{"BUILD.bazel", "BUILD"} {
		if _, err := fs.Stat(root, path.Join(dir, name)); err == nil {
			return name
		}
	}
	return ""
}

// Match ** as zero or more whole components. path.Match handles * within one component.
func match(pattern, file string) bool {
	head, rest, _ := strings.Cut(pattern, "/")
	part, tail, _ := strings.Cut(file, "/")
	if head == "**" {
		return rest == "" || match(rest, file) || (tail != "" && match(pattern, tail))
	}
	if strings.HasPrefix(part, ".") && head != "*" && !strings.HasPrefix(head, ".") {
		return false
	}
	ok, _ := path.Match(head, part)
	if !ok || rest == "" {
		return ok && tail == ""
	}
	return tail != "" && match(rest, tail)
}

func glob(root fs.FS) *starlark.Builtin {
	return starlark.NewBuiltin("glob", func(_ *starlark.Thread, fn *starlark.Builtin, args starlark.Tuple, kwargs []starlark.Tuple) (starlark.Value, error) {
		var include, exclude *starlark.List
		var allowEmpty bool
		if err := starlark.UnpackArgs(fn.Name(), args, kwargs, "include", &include, "exclude?", &exclude, "allow_empty?", &allowEmpty); err != nil {
			return nil, err
		}
		var files []string
		err := fs.WalkDir(root, ".", func(file string, e fs.DirEntry, err error) error {
			if err != nil {
				return err
			}
			if e.IsDir() && file != "." && buildFile(root, file) != "" {
				return fs.SkipDir
			}
			if e.Type().IsRegular() {
				files = append(files, file)
			}
			return nil
		})
		if err != nil {
			return nil, err
		}
		matches := make(map[string]bool)
		for pass, patterns := range []*starlark.List{include, exclude} {
			if patterns == nil {
				continue
			}
			for i := range patterns.Len() {
				pattern, ok := starlark.AsString(patterns.Index(i))
				if !ok {
					return nil, fmt.Errorf("glob requires string patterns")
				}
				any := false
				for _, file := range files {
					if match(pattern, file) {
						matches[file] = pass == 0
						any = true
					}
				}
				if !any && pass == 0 && !allowEmpty {
					return nil, fmt.Errorf("no matches for %q", pattern)
				}
			}
		}
		slices.Sort(files)
		var out []starlark.Value
		for _, file := range files {
			if matches[file] {
				out = append(out, starlark.String(file))
			}
		}
		if len(out) == 0 && !allowEmpty {
			return nil, fmt.Errorf("empty glob result")
		}
		return starlark.NewList(out), nil
	})
}
