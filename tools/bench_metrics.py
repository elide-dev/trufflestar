"""Measure one Bazel invocation without running a profiler in the target.

The client execs the server in batch mode, so they share one process measurement.
In daemon mode the server row covers just that process, including background work
during the RPC. Neither row includes workers or compiler subprocesses. Use the
actual Bazel binary, since a wrapper that forks will be measured in its place.

RSS peaks are sampled, not lifetime high-water marks carried into a warm run.
Darwin reports task instructions since process creation or the preceding snapshot.
Linux counts user instructions from attachment and can miss early startup. Never
compare instruction counts across these two collection methods.
"""

import ctypes
from datetime import datetime
import os
from pathlib import Path
import re
import select
import struct
import subprocess
import sys
import time


_LIBC = ctypes.CDLL(None, use_errno=True)
_INTERVAL = 0.010


def darwin_task(pid):
    # sys/resource.h, rusage_info_v4: a 16-byte UUID and 35 uint64_t fields.
    # ri_resident_size is in bytes. ri_instructions excludes ri_child_* usage.
    usage = (ctypes.c_uint64 * 37)()
    if _LIBC.proc_pid_rusage(pid, 4, ctypes.byref(usage)) != 0:
        error = ctypes.get_errno()
        raise OSError(error, os.strerror(error))
    # ri_phys_footprint is the process footprint charged by Darwin, including
    # compressed private pages that need not be present in ri_resident_size.
    return usage[8], usage[31], usage[9]


def _darwin(pid):
    rss, instructions, _ = darwin_task(pid)
    return rss, instructions


def _linux_rss(pid):
    with open(f"/proc/{pid}/status", "rb") as status:
        for line in status:
            if line.startswith(b"VmRSS:"):
                return int(line.split()[1]) * 1024
    return None  # A terminated process no longer has an address space.


def _linux_counters(pid, fds):
    # linux/perf_event.h. Open one event per existing thread. inherit_thread
    # (Linux 5.13+) covers newly created threads but excludes forked build actions.
    syscall = {"x86_64": 298, "aarch64": 241}.get(os.uname().machine)
    if syscall is None:
        raise OSError("unsupported perf_event_open architecture")
    attr = ctypes.create_string_buffer(128)
    flags = (1 << 1) | (1 << 5) | (1 << 6) | (1 << 35)
    # PERF_TYPE_HARDWARE, PERF_COUNT_HW_INSTRUCTIONS, enabled/running times.
    struct.pack_into("=IIQQQQQ", attr, 0, 0, len(attr), 1, 0, 0, 3, flags)
    for tid in os.listdir(f"/proc/{pid}/task"):
        fd = _LIBC.syscall(syscall, ctypes.byref(attr), int(tid), -1, -1, 8)
        if fd < 0:
            error = ctypes.get_errno()
            raise OSError(error, os.strerror(error))
        fds.append(fd)


def _linux_total(fds):
    total = active = 0
    for fd in fds:
        count, enabled, running = struct.unpack("=QQQ", os.read(fd, 24))
        if enabled != running:
            raise OSError(f"perf multiplexed or unscheduled ({running}/{enabled} ns)")
        active += running
        total += count
    if not total:
        raise OSError(
            f"zero instructions across {len(fds)} events, {active} ns running"
        )
    return total


class _Task:
    def __init__(self, name, notes):
        self.name = name
        self.notes = notes
        self.pid = None
        self.fds = []
        self.start = self.peak = self.end = self.instructions = None
        self.previous = None
        self.reused = False

    def note(self, reason):
        message = f"{sys.platform} {self.name}: {reason}"
        if message not in self.notes:
            self.notes.append(message)

    def attach(self, pid, reused=False):
        self.pid = pid
        self.reused = reused
        if sys.platform == "linux":
            try:
                _linux_counters(pid, self.fds)
            except OSError as exc:
                self.close()
                self.note(f"perf_event_open unavailable ({exc})")
        self.sample()
        if reused:
            self.start = self.rss
            self.previous = self.count

    def sample(self):
        self.rss = self.count = None
        try:
            if sys.platform == "darwin":
                self.rss, self.count = _darwin(self.pid)
            elif sys.platform == "linux":
                self.rss = _linux_rss(self.pid)
            else:
                self.note("no process counters on this platform")
        except (AttributeError, OSError) as exc:
            self.note(f"cannot sample process ({exc})")
        if self.rss:
            self.peak = max(self.peak or 0, self.rss)

    def finish(self, persistent):
        if self.pid is None:
            self.note("no server PID")
            return
        if persistent or sys.platform == "darwin":
            self.sample()
        if persistent:
            self.end = self.rss or None
        if self.fds:
            try:
                self.instructions = _linux_total(self.fds)
            except (OSError, struct.error) as exc:
                self.note(f"cannot read perf counters ({exc})")
        elif self.count is not None:
            if not self.reused:
                self.instructions = self.count
            elif self.previous is not None:
                self.instructions = self.count - self.previous
        if self.instructions is not None and self.instructions <= 0:
            self.note("retired instruction counter unavailable or reset")
            self.instructions = None

    def close(self):
        for fd in self.fds:
            os.close(fd)
        self.fds.clear()

    def report(self):
        return dict(
            pid=self.pid,
            instructions=self.instructions,
            # On Darwin we can also account for daemon work between RPCs.
            **(
                {"instructions_at_exit": self.count}
                if self.reused and self.count is not None and self.instructions
                else {}
            ),
            peak_rss_bytes=self.peak,
            rss_start_bytes=self.start,
            rss_end_bytes=self.end,
        )


def server_log_timing(path):
    return server_log_timings(path)[-1]


def server_log_timings(path):
    """Summarize each build on its command thread without exporting log text."""
    builds = []
    events = []
    thread = None
    timestamp_wait = None
    pattern = re.compile(
        r"^(\d{6} \d{2}:\d{2}:\d{2}\.\d+):\w (\d+) "
        r"\[com\.google\.devtools\.build\.lib\.([\w.$]+)\]"
    )
    with path.open(errors="replace") as stream:
        for line in stream:
            match = pattern.match(line)
            if not match:
                continue
            stamp, tid, source = match.groups()
            if source == "server.GrpcServerImpl.executeCommand" and "] [build," in line:
                if thread is not None:
                    raise ValueError("Incomplete command before next build")
                events.clear()
                thread = tid
                timestamp_wait = None
            if tid != thread:
                continue
            if (
                source
                == "util.io.TimestampGranularityMonitor.waitForTimestampGranularity"
            ):
                wait = re.search(r"\] Waited for (\d+)ms ", line)
                if wait:
                    timestamp_wait = int(wait[1])
            events.append((datetime.strptime(stamp, "%y%m%d %H:%M:%S.%f"), source))
            if source == "server.CommandManager$RunningCommand.close":
                builds.append(_command_timing(events, timestamp_wait))
                thread = None
    if not builds or thread is not None:
        raise ValueError("Expected a completed build in Bazel's server log")
    return builds


def _command_timing(events, timestamp_wait):
    gap, before, after = max(
        ((b - a).total_seconds(), first, second)
        for (a, first), (b, second) in zip(events, events[1:])
    )
    return {
        "timestamp_wait_ms": timestamp_wait,
        "dispatch_to_close_ms": round(
            (events[-1][0] - events[0][0]).total_seconds() * 1000
        ),
        "longest_gap_ms": round(gap * 1000),
        "before": before,
        "after": after,
    }


def resident_bytes(pid):
    """Snapshot the same daemon RSS counter used during timed measurements."""
    if sys.platform == "darwin":
        return _darwin(pid)[0]
    if sys.platform == "linux":
        return _linux_rss(pid)
    raise OSError("RSS measurements require macOS or Linux")


def _pid(path):
    try:
        value = int(path.read_text())
        return value if value > 0 else None
    except (OSError, ValueError):
        return None


def measure(command, *, cwd, env, output_base, daemon, trace=None, stdout_file=None):
    """Return (CompletedProcess, JSON-ready metrics).

    By default stdout contains merged text output. Supply an open binary file
    to redirect stdout unchanged and collect only stderr as text.
    Use a fresh output_base for cold, then reuse it without restarting the
    daemon for warm. Missing observations are None, including a batch client
    row and endpoint RSS for processes that no longer exist.
    """
    notes = []
    server = _Task("server", notes)
    client = _Task("client", notes) if daemon else server
    pidfile = Path(output_base) / "server/server.pid.txt"
    data = bytearray()
    chunks = []
    waits = {}
    next_wait = 0.1
    try:
        if daemon and (pid := _pid(pidfile)):
            server.attach(pid, reused=True)
        started = time.perf_counter()
        with subprocess.Popen(
            command,
            cwd=cwd,
            env=env,
            stdout=subprocess.PIPE if stdout_file is None else stdout_file,
            stderr=subprocess.STDOUT if stdout_file is None else subprocess.PIPE,
        ) as proc:
            client.attach(proc.pid)
            pipe = proc.stdout if stdout_file is None else proc.stderr
            # Drain output while waiting for the command. Sample in this thread
            # so there is no helper process or sampler thread startup per build.
            next_sample = started
            while True:
                now = time.perf_counter()
                if now >= next_sample:
                    client.sample()
                    if (
                        trace is not None
                        and sys.platform == "linux"
                        and now - started >= next_wait
                    ):
                        next_wait = now - started + 0.1
                        try:
                            tasks = Path(f"/proc/{proc.pid}/task")
                            waits[round((now - started) * 1000)] = {
                                "main": (tasks / str(proc.pid) / "wchan")
                                .read_text()
                                .strip(),
                                "threads": len(list(tasks.iterdir())),
                            }
                        except OSError:
                            pass  # The client may already have exited.
                    if daemon:
                        if server.pid:
                            server.sample()
                        elif pid := _pid(pidfile):
                            server.attach(pid)
                    # Bazel publishes the PID just before exec. Check early on
                    # Linux, where the hardware counter has to be attached live.
                    discovering = not server.pid and sys.platform == "linux"
                    next_sample = now + (0.001 if discovering else _INTERVAL)
                if select.select([pipe], [], [], max(0, next_sample - now))[0]:
                    chunk = os.read(pipe.fileno(), 65536)
                    if not chunk:
                        break
                    if trace is not None:
                        chunks.append((len(data), time.perf_counter() - started))
                    data.extend(chunk)
            # Darwin keeps the final task counters until the child is reaped.
            os.waitid(os.P_PID, proc.pid, os.WEXITED | os.WNOWAIT)
            seconds = time.perf_counter() - started
            if daemon:
                pid = _pid(pidfile)
                if pid and not server.pid:
                    server.attach(pid)
                if pid == server.pid:
                    server.finish(persistent=True)
                else:
                    server.note("server stopped or restarted during invocation")
            client.finish(persistent=False)
            status = proc.wait()
    finally:
        client.close()
        server.close()
    if trace is not None:
        # Keep only allowlisted phases, never command lines or environment data.
        for marker in (
            b"Running (pid=",
            b"Acquired the client lock",
            b"Trying to connect to server",
            b"Connected (server pid=",
            b"Released the client-side locks",
            b"INFO: Analyzed target",
            b"INFO: Build completed successfully",
            b"RECV_STATUS_ON_CLIENT",
            b"grpc_completion_queue_destroy(",
            b"grpc_call_unref(",
            b"grpc_metadata_array_destroy(",
        ):
            start = data.rfind(marker)
            if start >= 0:
                end = start + len(marker)
                elapsed = next(t for offset, t in reversed(chunks) if offset < end)
                trace.append((marker.decode(), round(elapsed * 1000, 3)))
    text = data.decode(errors="replace")
    result = subprocess.CompletedProcess(
        command,
        status,
        stdout=text if stdout_file is None else None,
        stderr=text if stdout_file is not None else None,
    )
    return result, dict(
        **({"client_waits_ms": waits} if trace is not None else {}),
        seconds=seconds,
        server=server.report(),
        client=client.report() if daemon else None,
        instruction_source={
            "darwin": "proc_pid_rusage.v4",
            "linux": "perf_event_open instructions:u from attachment",
        }.get(sys.platform),
        rss_sample_ms=int(1000 * _INTERVAL),
        notes=notes,
    )
