"""Sample the Bazel daemon's RSS within CodSpeed's measured windows."""

from concurrent.futures import ThreadPoolExecutor
import json
from threading import Event
import time

from bench_metrics import resident_bytes

PHASES = ("cold", "warm", "hot")


def sample(pid):
    server = resident_bytes(pid)
    if not server:
        return None
    return time.monotonic_ns(), pid, server


def observe(pidfile, run):
    done = Event()

    def poll():
        samples = []
        while not done.is_set():
            try:
                pid = int(pidfile.read_text())
                if pid > 0 and (row := sample(pid)):
                    samples.append(row)
            except (OSError, ValueError):
                pass
            done.wait(0.01)
        return samples

    with ThreadPoolExecutor(1) as pool:
        reading = pool.submit(poll)
        try:
            run()
        finally:
            done.set()
        return reading.result()


def summarize(folder, samples, pid, names):
    results = list((folder / "results").glob("*.json"))
    if len(results) != 1:
        raise ValueError("Expected exactly one CodSpeed result")
    data = json.loads(results[0].read_text())
    meta = json.loads((folder / "walltime.metadata").read_text())
    if (
        data["instrument"]["type"] != "walltime"
        or meta["integration"][0] != "exec-harness"
    ):
        raise ValueError("Expected CodSpeed walltime exec harness")
    windows = []
    start = None
    for marker in meta["markers"]:
        if "RoundStart" in marker:
            if start is not None or (windows and marker["RoundStart"] < windows[-1][1]):
                raise ValueError("Nested or out-of-order CodSpeed rounds")
            start = marker["RoundStart"]
        if "RoundEnd" in marker:
            if start is None or marker["RoundEnd"] <= start:
                raise ValueError("Invalid CodSpeed round")
            windows.append((start, marker["RoundEnd"]))
            start = None
    if start is not None:
        raise ValueError("Unfinished CodSpeed round")
    report = {}
    for phase, wanted, bench, (begin, end) in zip(
        PHASES, names, data["benchmarks"], windows, strict=True
    ):
        stats = bench["stats"]
        if (
            bench["name"] != wanted
            or stats["rounds"] != 1
            or stats["iter_per_round"] != 1
            or abs(stats["median_ns"] - (end - begin)) > 1
        ):
            raise ValueError("Wrong phase, order or round count")
        rows = [row for row in samples if begin <= row[0] <= end]
        if not rows or {row[1] for row in rows} != {pid}:
            raise ValueError(f"{phase} missing daemon samples or server restarted")
        report[phase] = dict(
            elapsed_ns=end - begin,
            server_peak_rss=max(r[2] for r in rows),
            server_end_rss=rows[-1][2],
            samples=len(rows),
            max_gap_ns=max([b[0] - a[0] for a, b in zip(rows, rows[1:])] or [0]),
        )
    return report
