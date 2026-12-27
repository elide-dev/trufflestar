"""Sample the Bazel daemon's RSS within CodSpeed's measured windows."""

from concurrent.futures import ThreadPoolExecutor
import json
from threading import Event
import time

from bench_metrics import resident_bytes

PHASES = ("cold", "warm", "hot")
IDLE_SECONDS = 12
RETENTION_RSS = ("rss_before_gc", "rss_after_gc", "rss_after_idle")
GC_KEYS = (
    "server_pid",
    "used-heap-size",
    "committed-heap-size",
    "gc-count",
    "used-heap-size-after-gc",
    "gc-count",
    "committed-heap-size",
)


def retention_error(sample, idle_seconds):
    if not isinstance(sample, dict):
        return "missing retention sample"
    for field in RETENTION_RSS:
        if type(sample.get(field)) is not int or sample[field] <= 0:
            return f"missing or invalid {field}"
    before, after = sample.get("gc_count_before"), sample.get("gc_count_after")
    if type(before) is not int or type(after) is not int or not 0 <= before < after:
        return "unconfirmed garbage collection"
    idle_ns = sample.get("idle_ns")
    if type(idle_ns) is not int or idle_ns < idle_seconds * 10**9:
        return "incomplete idle interval"
    return ""


def retention(pidfile, pid, info):
    """Request GC after all timed builds and observe one daemon without polling Bazel."""

    def snapshot():
        if pid <= 0 or int(pidfile.read_text()) != pid:
            raise ValueError("Bazel server changed during retention measurement")
        rss = resident_bytes(pid)
        if not rss or rss < 0:
            raise ValueError("Missing daemon RSS during retention measurement")
        return rss

    before = snapshot()
    start = time.monotonic_ns()
    # Bazel evaluates the requested info items in order, including duplicates.
    # Bracket System.gc() inside a single request so idle tasks cannot intervene.
    output = info(*GC_KEYS)
    finished = time.monotonic_ns()
    immediate = snapshot()
    values = []
    for expected, line in zip(GC_KEYS, output.splitlines(), strict=True):
        key, _, value = line.partition(": ")
        if key != expected or not value:
            raise ValueError(f"Expected ordered Bazel info item {expected}")
        values.append(value)
    server, used, committed, first, retained, last, final = values
    if int(server) != pid:
        raise ValueError("GC request reached a different Bazel server")
    if not 0 <= int(first) < int(last):
        raise ValueError("Bazel GC count did not advance around the GC request")

    # Uncommitting heap pages may lag the request. Leave normal idle tasks on.
    time.sleep(IDLE_SECONDS)
    idle = snapshot()
    return dict(
        rss_before_gc=before,
        rss_after_gc=immediate,
        rss_after_idle=idle,
        idle_ns=time.monotonic_ns() - finished,
        info_elapsed_ns=finished - start,
        gc_count_before=int(first),
        gc_count_after=int(last),
        used_heap_before_gc=used,
        used_heap_after_gc=retained,
        committed_heap_before_gc=committed,
        committed_heap_after_gc=final,
    )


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
