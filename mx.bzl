"""Expose rules_mx's suite importer without adding its full build graph to consumers."""

load("@rules_mx//mx:suites.bzl", _mx_suite = "mx_suite")

mx_suite = _mx_suite
