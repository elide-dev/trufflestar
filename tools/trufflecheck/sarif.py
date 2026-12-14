"""Report Trufflecheck diagnostics from the existing Bazel test invocation."""

from collections import Counter
import hashlib
import json
from pathlib import Path
import re


ROOT = Path(__file__).resolve().parents[2]
REPORT = ROOT / "dist/trufflecheck.sarif"
LEVEL = {"error": "error", "warning": "warning", "Note": "note"}
DIAGNOSTIC = re.compile(
    r"^(?:[^\n]*?/)?(src/main/java/dev/trufflestar/\w+\.java):(\d+):(?:\d+:)?\s*"
    r"(error|warning|Note): \[(Truffle\w+)\] (.+)$",
    re.MULTILINE,
)


def analyze(events, code, root=ROOT):
    """A failed compile may report findings. Only a complete success can clear them."""
    stderr = []
    compiled = javac_failed = complete = False
    exit_name = None
    for event in events:
        complete = event.get("lastMessage", False)
        if "finished" in event:
            exit_name = event["finished"]["exitCode"]["name"]
        target = event.get("id", {}).get("targetCompleted", {})
        if target.get("label") == "//:starlark":
            compiled |= event.get("completed", {}).get("success", False)
        action = event.get("action", {})
        if action.get("label") == "//:starlark" and action.get("type") == "Javac":
            javac_failed |= bool(action.get("exitCode"))
        if "progress" in event:
            stderr.append(event["progress"].get("stderr", ""))

    clean = code == 0 and exit_name == "SUCCESS" and compiled
    if not complete or not (clean or (javac_failed and exit_name == "BUILD_FAILURE")):
        if code == 0:
            raise ValueError("Missing complete Bazel results for //:starlark")
        return None

    # Use the same rule IDs as the compiler. Only source diagnostics go into
    # SARIF. The original events can contain credentials and command lines.
    rules = sorted(
        set(
            re.findall(r'"-Xep:(Truffle\w+):ERROR"', (root / "BUILD.bazel").read_text())
        )
    )
    if not rules:
        raise ValueError("Missing Trufflecheck rules in BUILD.bazel")
    results = []
    occurrences = Counter()
    for uri, line, severity, rule, text in dict.fromkeys(
        DIAGNOSTIC.findall("".join(stderr))
    ):
        if rule not in rules:
            raise ValueError(f"Unrecognized Trufflecheck rule {rule}")
        # Like Komodo's ratchet, distinguish repeated findings without making
        # their identities depend on line numbers or the worktree path.
        source = (root / uri).read_text().splitlines()[int(line) - 1].strip()
        key = (rule, uri, source)
        occurrences[key] += 1
        fingerprint = hashlib.sha256(
            "\0".join((*key, str(occurrences[key]))).encode()
        ).hexdigest()[:32]
        results.append(
            {
                "ruleId": rule,
                "level": LEVEL[severity],
                "message": {"text": text.strip()},
                "locations": [
                    {
                        "physicalLocation": {
                            "artifactLocation": {"uri": uri},
                            "region": {"startLine": int(line)},
                        }
                    }
                ],
                "partialFingerprints": {"primaryLocationLineHash": fingerprint},
            }
        )
    if not results and not clean:
        return None
    driver = {
        "name": "Trufflecheck",
        "informationUri": "https://github.com/elide-dev/trufflecheck",
        "rules": [
            {"id": rule, "defaultConfiguration": {"level": "error"}} for rule in rules
        ],
    }
    return {
        "$schema": "https://json.schemastore.org/sarif-2.1.0.json",
        "version": "2.1.0",
        "runs": [{"tool": {"driver": driver}, "results": results}],
    }


def write_report(events, code):
    with events.open() as stream:
        report = analyze(map(json.loads, stream), code)
    if report is not None:
        REPORT.parent.mkdir(exist_ok=True)
        REPORT.write_text(json.dumps(report, indent=2) + "\n")
        print(
            f"Trufflecheck: {len(report['runs'][0]['results'])} findings in {REPORT.relative_to(ROOT)}"
        )
