"""Join Darwin task counters to warm CodSpeed exec-harness windows."""

from bisect import bisect_left
from concurrent.futures import ThreadPoolExecutor
import json
import math
from statistics import mean, median
from threading import Event
import time

from bench_metrics import _darwin


def summarize(profile, samples, *, single=False):
    files = list((profile / "results").glob("*.json"))
    if len(files) != 1:
        raise ValueError("Expected one fresh CodSpeed result")
    results = json.loads(files[0].read_text())
    meta = json.loads((profile / "walltime.metadata").read_text())
    if (
        results["instrument"]["type"] != "walltime"
        or meta["integration"][0] != "exec-harness"
    ):
        raise ValueError("Expected a CodSpeed walltime exec-harness result")
    groups = []
    for marker in meta["markers"]:
        if "SampleStart" in marker:
            groups.append([])
        elif "RoundStart" in marker:
            start = marker["RoundStart"]
        elif "RoundEnd" in marker:
            groups[-1].append((start, marker["RoundEnd"]))
    report = []
    for (_, uri), result, rounds in zip(
        meta["uri_by_ts"], results["benchmarks"], groups, strict=True
    ):
        durations = [end - start for start, end in rounds]
        stats = result["stats"]
        if single and (stats["rounds"] != 1 or stats["warmup_iters"] != 0):
            raise ValueError("Expected a single command without warmup")
        if (
            result["uri"] != uri
            or not durations
            or stats["iter_per_round"] != 1
            or len(durations) != stats["rounds"]
            or abs(median(durations) - stats["median_ns"]) > 1
            or abs(mean(durations) - stats["mean_ns"]) > 1
        ):
            raise ValueError(f"Unmatched CodSpeed rounds for {uri}")
        # Include work between adjacent commands, excluding warmup and symbolication.
        rows = samples[result["name"]] if isinstance(samples, dict) else samples
        times = [row[0] for row in rows]
        first = bisect_left(times, rounds[0][0])
        last = bisect_left(times, rounds[-1][1])
        if not 0 < first < last < len(times):
            raise ValueError("Task samples do not span the CodSpeed rounds")
        rss = [row[1] for row in rows[first:last]]
        delta = rows[last][2] - rows[first][2]
        if delta <= 0 or min(rss) <= 0:
            raise ValueError("Missing daemon counters")
        report.append(
            {
                "name": result["name"],
                "rounds": len(rounds),
                "median_ns": stats["median_ns"],
                "p95_ns": sorted(durations)[math.ceil(0.95 * len(durations)) - 1],
                "mean_ns": stats["mean_ns"],
                "daemon_instructions": delta,
                "median_resident_bytes": median(rss),
                "max_resident_bytes": max(rss),
                "max_sample_gap_ns": max(
                    b - a
                    for a, b in zip(times[first - 1 : last], times[first : last + 1])
                ),
            }
        )
    if not report:
        raise ValueError("No CodSpeed benchmarks")
    return report


def collect(pids, run):
    """Keep all polling in the driver, outside the measured command."""
    done = Event()

    def observe():
        rows = {key: [] for key in pids}
        while True:
            for key, pid in pids.items():
                rows[key].append((time.monotonic_ns(), *_darwin(pid)))
            if done.wait(0.003):
                return rows

    with ThreadPoolExecutor(max_workers=1) as pool:
        counters = pool.submit(observe)
        try:
            run()
        finally:
            done.set()
    return counters.result()


def record(folder, pidfile, run):
    pid = int(pidfile.read_text())
    samples = collect({"daemon": pid}, run)
    if int(pidfile.read_text()) != pid:
        raise ValueError("Discarding counters for a restarted daemon")
    report = summarize(folder, samples["daemon"])
    (folder / "daemon.json").write_text(json.dumps(report, indent=2) + "\n")
