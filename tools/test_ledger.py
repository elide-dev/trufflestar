"""Negative controls for work scheduling and compatibility evidence."""

from pathlib import Path
import runpy
import unittest


api = runpy.run_path(str(Path(__file__).with_name("ledger")))
parse, select, protect, validate = (
    api[name] for name in ("parse", "select", "protect", "validate")
)


def table(*rows):
    return "<!-- tasks -->\nheader\nrule\n" + "\n".join(rows) + "\n<!-- /tasks -->"


A = "| A-01 | open | - | a | do a | - |"
B = "| B-01 | open | - | a b | do b | - |"
C = "| C-01 | open | A-01 | c | do c | - |"
D = "| D-01 | open | - | d | do d | - |"


class LedgerTest(unittest.TestCase):
    def test_plan(self):
        tasks = parse(table(A, B, C, D))
        self.assertEqual(select(tasks, set(), 6), ["A-01", "D-01"])
        self.assertEqual(select(tasks, {"B-01"}, 6), ["D-01"])
        self.assertEqual(select(tasks, set(), 1), ["A-01"])
        with self.assertRaisesRegex(ValueError, "claimed"):
            select(tasks, {"A-01", "B-01"}, 6)

    def test_invalid_graph(self):
        for rows in (
            (A, A),
            (C,),
            (A.replace(" | - | a", " | C-01 | a"), C),
            (A, C.replace("open", "done")),
        ):
            with self.subTest(rows=rows), self.assertRaises(ValueError):
                parse(table(*rows))

    def test_case_history(self):
        gap = {"A-01.star": "# bazel value 1\n# gap value 0\ncapture(x)\n"}
        ok = {"A-01.star": "# bazel value 1\ncapture(x)\n"}
        protect(gap, ok)
        for before, after in (
            (ok, gap),
            (gap, {}),
            (gap, {"A-01.star": "# bazel value 0\ncapture(x)\n"}),
        ):
            with self.assertRaisesRegex(ValueError, "rewritten"):
                protect(before, after)
        with self.assertRaisesRegex(ValueError, "open or malformed"):
            validate(parse(table(A)), gap, closing="A-01")
        with self.assertRaisesRegex(ValueError, "requires"):
            validate(parse(table(A, C)), ok, closing="C-01")
        with self.assertRaisesRegex(ValueError, "no Bazel cases"):
            validate(parse(table(A, B)), ok, closing="B-01")
        for path in ("../README.md", "./README.md", ".git/HEAD", "LEDGER.md"):
            with (
                self.subTest(path=path),
                self.assertRaisesRegex(ValueError, "evidence"),
            ):
                validate(parse(table(A, B)), ok, closing="B-01", proof=path)
        with self.assertRaisesRegex(ValueError, "evidence"):
            validate(parse(table(A.replace("open", "done"))), ok)

    def test_error_case_history(self):
        error = {
            "A-01.star": "# bazel error slice step cannot be zero\ncapture('x'[::0])\n"
        }
        validate(parse(table(A)), error, closing="A-01")
        with self.assertRaisesRegex(ValueError, "rewritten"):
            protect(error, {"A-01.star": "# bazel value 0\ncapture(0)\n"})
        for header in ("# bazel error", "# bazel error ", "# bazel failure anything"):
            with (
                self.subTest(header=header),
                self.assertRaisesRegex(ValueError, "missing reference"),
            ):
                validate(parse(table(A)), {"A-01.star": header + "\ncapture(0)\n"})


if __name__ == "__main__":
    unittest.main()
