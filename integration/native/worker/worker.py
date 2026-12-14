#!/usr/bin/env python3
"""Minimal Bazel singleplex JSON worker. Every request leaves an execution witness."""

import json
import os
from pathlib import Path
import sys

if __name__ == "__main__":
    if "--persistent_worker" not in sys.argv:
        sys.exit("worker strategy required")
    for sequence, line in enumerate(sys.stdin, start=1):
        request = json.loads(line)
        source, target = map(Path, request["arguments"])
        target.write_text(f"{os.getpid()} {sequence} {source.read_text()}")
        print(
            json.dumps({"exitCode": 0, "requestId": request.get("requestId", 0)}),
            flush=True,
        )
