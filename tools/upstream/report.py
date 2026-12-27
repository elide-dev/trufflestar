"""Paired wall-time and sampled RSS comparisons. Only publish complete pairs."""

from statistics import median

from metrics import PHASES, retention_error

MIB = 1024**2


def index_rows(data):
    return {(r["project"], r["lane"], r["round"]): r for r in data["trials"]}


def paired(data, project, lane):
    rows = index_rows(data)
    pairs = []
    for i in range(1, data["config"]["rounds"] + 1):
        baseline = data["config"].get("control", "stock")
        control = rows.get((project, baseline, i))
        variant = rows.get((project, lane, i))
        if not control or not variant:
            return [], "incomplete"
        if protocol := data["config"].get("retention"):
            for trial in (control, variant):
                if error := retention_error(
                    trial.get("retention"), protocol["idle_seconds"]
                ):
                    return [], f"{trial['lane']} round {i} — {error}"
        reference, output = control["output"], variant["output"]
        if "archive" in data["config"]["projects"][project]:
            if (
                not reference.get("objects")
                or not reference.get("object_names")
                or not reference.get("object_bytes")
            ):
                return [], "empty native archive"
            if reference != output:
                return [], "native object mismatch"
            pairs.append((control, variant))
            continue
        if project == "dagger" and lane == "elide":
            if not reference.get("api") or reference["api"] != output.get("api"):
                return [], "Kotlin class API mismatch"
        if reference["class_names"] != output["class_names"]:
            return [], "class names differ"
        if (lane in ("banda", "cosmo") or baseline == "elide-defaults") and reference[
            "class_bytes"
        ] != output["class_bytes"]:
            return [], "compiler class bytes differ"
        if baseline in ("elide-defaults", "banda"):
            for phase in PHASES:
                a, b = control["phases"][phase], variant["phases"][phase]
                if (
                    a["target_routes"] != b["target_routes"]
                    or a["routes"] != b["routes"]
                ):
                    return [], f"{phase} compiler routes differ"
        pairs.append((control, variant))
    return pairs, ""


def summarize(pairs, phase):
    def values(column, key):
        return [p[column]["phases"][phase][key] for p in pairs]

    ratios = [
        stock / variant
        for stock, variant in zip(
            values(0, "elapsed_ns"), values(1, "elapsed_ns"), strict=True
        )
    ]

    return {
        "ms": [median(values(i, "elapsed_ns")) / 1e6 for i in (0, 1)],
        "speedup": median(ratios),
        "range": (min(ratios), max(ratios)),
        "server": [median(values(i, "server_peak_rss")) / MIB for i in (0, 1)],
        "server_delta": median(
            (v - s) / MIB
            for s, v in zip(
                values(0, "server_peak_rss"), values(1, "server_peak_rss"), strict=True
            )
        ),
    }


def route_label(pairs):
    def kind(key):
        lanes = {name for _, r in pairs for name, count in r[key].items() if count}
        return "mixed" if len(lanes) > 1 else next(iter(lanes), "unknown")

    return f"{kind('target_routes')} / {kind('routes')}"


def retention_table(rows, origin, idle_seconds, score):
    def peak(trial):
        return max(trial["phases"][phase]["server_peak_rss"] for phase in PHASES)

    def settled(trial):
        return trial["retention"]["rss_after_idle"]

    def change(trial):
        return settled(trial) - trial["retention"]["rss_before_gc"]

    table = [
        "| Project | Candidate | Post-GC RSS | Δ vs control | Peak RSS | Before GC | At return | RSS change after GC |",
        "|---|---|---:|---:|---:|---:|---:|---:|",
    ]
    summaries = {}
    for project, title, pairs in rows:

        def medians(read):
            return [median(read(pair[i]) for pair in pairs) / MIB for i in (0, 1)]

        control, variant = medians(settled)
        delta = median(settled(v) - settled(c) for c, v in pairs) / MIB
        summaries.setdefault(title, []).append((control, variant, delta))
        cells = [f"{control:.1f} → {variant:.1f}", f"{delta:+.1f}"]
        for read in (
            peak,
            lambda t: t["retention"]["rss_before_gc"],
            lambda t: t["retention"]["rss_after_gc"],
            change,
        ):
            a, b = medians(read)
            cells.append(f"{a:.1f} → {b:.1f}")
        table.append(f"| {project} | {title} | {' | '.join(cells)} |")

    lines = ["### Post-GC RSS", ""]
    if score:
        for title, values in summaries.items():
            controls, variants, deltas = zip(*values)
            lines += [
                f"**{title} · {median(variants):.1f} MiB** vs {median(controls):.1f} MiB for {origin} "
                f"across target medians. {title} had lower post-GC RSS on "
                f"{sum(d < 0 for d in deltas)}/{len(values)} targets.",
                "",
            ]
    return [
        *lines,
        f"Post-GC RSS measures the Bazel server alone after a confirmed GC request and "
        f"{idle_seconds} seconds idle. Peak RSS is the highest reading across the three "
        "timed builds in each trial. Arrows show "
        f"{origin} → candidate medians in MiB. Δ vs control is the median paired "
        "post-GC difference.",
        "",
        *table,
        "",
        "Before GC and At return bracket the untimed `bazel info` request. "
        "RSS change after GC is the median of settled minus pre-request RSS for each "
        "server. Negative values mean less resident memory. This includes idle work "
        "and page release and does not measure the size of discarded objects.",
        "",
    ]


def render(data, previous=None):
    config = data["config"]
    host = config["host"]
    baseline = config.get("control", "stock")
    tuning = baseline == "elide-defaults"
    portable = baseline == "banda"
    origin = {
        "banda": "native Banda",
        "elide-defaults": "Elide defaults",
        "stock": "stock",
    }[baseline]
    version = data["banda"]["version"]
    if baseline == "stock":
        version = f"{config['stock']['version']} vs {version}"
    comparable = (
        previous is not None
        and config == previous.get("config")
        # The order determines which variant goes first for each project.
        and list(config["lanes"]) == list(previous["config"]["lanes"])
    )
    rounds = (
        "1 paired round"
        if config["rounds"] == 1
        else f"{config['rounds']} paired rounds"
    )
    description = "Banda uses the stock compiler."
    if portable:
        description = (
            "The Cosmo bundle runs via `/bin/sh` on each command, including verification and extraction. "
            "The control executes its byte-identical native payload directly. Both use the same stock compilers."
        )
    elif tuning:
        description = "Both configurations use the same Banda and Elide binaries."
    elif any("elide" in lanes for lanes in config["lanes"].values()):
        description += " Banda + Elide uses the tuned workers."
    jvm = any("archive" not in spec for spec in config["projects"].values())
    if jvm:
        version += f" · JDK {config['jdk']}"
    if any("elide" in lanes for lanes in config["lanes"].values()):
        version += f" · rules_elide `{config['overlay']['rules_elide'][:12]}` · Elide {config['overlay']['elide']}"
        description += " Routes show the requested target / all observed dispatches, including fallbacks."
    lines = [
        f"## Upstream builds on {host['platform']} · {host['cpu']}",
        "",
        f"{data['date']} UTC · `{data['revision'][:12]}` · {rounds} · {config['jobs']} jobs · CodSpeed {config['codspeed']} with profiling",
        "",
        version,
        "",
        "Cold starts a new server after fetching dependencies. Warm edits one source and recompiles it. Hot rebuilds unchanged on the same server.",
        "",
        f"Each pair shows {origin} → candidate medians. Speedup is the median of baseline time divided by candidate time. Above 1× favors the candidate. RSS measures the Bazel server alone, in MiB. Δ RSS is the median paired difference in sampled peaks.",
        "",
        description,
        "",
    ]
    if config.get("banda_first_tier_threshold") is not None:
        lines += [
            "**Experimental settings.** Banda uses "
            f"`--host_jvm_args=-Dpolyglot.engine.FirstTierCompilationThreshold={config['banda_first_tier_threshold']}`. "
            "Stock Bazel keeps its defaults.",
            "",
        ]
    if config.get("install_elide_once"):
        lines += [
            "All Elide trials share a verified installation. Compiler and Java version probes ran before timing. Each trial starts fresh workers.",
            "",
        ]
    if config["rounds"] == 1:
        lines.extend(
            [
                "**Exploratory single round.** Repeat before drawing performance conclusions.",
                "",
            ]
        )
    else:
        lines.extend(
            [
                "Brackets give the lowest and highest paired speedups. A range spanning 1× means the advantage was inconsistent.",
                "",
            ]
        )
    if previous is not None:
        if comparable:
            lines += [
                f"Changes vs `{previous['revision'][:12]}` show candidate time and server RSS. Negative values favor the new build.",
                "",
            ]
        else:
            lines += [
                "Previous run has different inputs or host settings. Trend omitted.",
                "",
            ]
    errors = []
    start = len(lines)
    outcomes = {}
    retention = []
    for project, spec in config["projects"].items():
        lines += [
            f"### {project} · `{spec['target']}`",
            "",
            f"[{spec['repo']} @ {spec['rev'][:10]}](https://github.com/{spec['repo']}/tree/{spec['rev']}) · edit `{spec['edit'].split('/')[-1]}`",
            "",
        ]
        table = [
            (
                "| Candidate | Phase | Time (ms) | Speedup | Peak RSS | Δ RSS |"
                if config.get("retention")
                else "| Candidate | Phase | Time (ms) | Speedup | Server RSS | Δ RSS |"
            )
            + (" Δ time vs prior | Δ RSS vs prior |" if comparable else ""),
            "|---|---|---:|---:|---:|---:|" + ("---:|---:|" if comparable else ""),
        ]
        for lane in config["lanes"][project]:
            if lane == baseline:
                continue
            title = {
                "cosmo": "Cosmo",
                "banda": "Banda",
                "elide": "Tuned Elide" if tuning else "Banda + Elide",
            }[lane]
            pairs, error = paired(data, project, lane)
            if error:
                errors.append(f"{project} / {title} — {error}")
                continue
            if config.get("retention"):
                retention.append((project, title, pairs))
            prior = paired(previous, project, lane)[0] if comparable else None
            if "archive" in spec:
                count = pairs[0][1]["output"]["objects"]
                unit = "object" if count == 1 else "objects"
                note, route = "matching object bytes", ""
            else:
                different = any(
                    c["output"]["class_bytes"] != v["output"]["class_bytes"]
                    for c, v in pairs
                )
                note = (
                    "same names, different class bytes"
                    if different
                    else "matching class bytes"
                )
                if project == "dagger" and lane == "elide":
                    note += ", matching public JVM signatures"
                route = f" · routes {route_label(pairs)}" if lane == "elide" else ""
                count = pairs[0][1]["output"]["classes"]
                unit = "class" if count == 1 else "classes"
            lines += [
                f"{title} · {count:,} {unit} · {note}{route}",
                "",
            ]
            for phase in PHASES:
                result = summarize(pairs, phase)
                outcomes.setdefault((title, phase), []).append(
                    (result["speedup"] > 1, result["server_delta"] < 0)
                )
                trend = ""
                if prior and (
                    lane != "elide" or route_label(prior) == route_label(pairs)
                ):
                    before = summarize(prior, phase)
                    trend = "".join(
                        f" {result[k][1] / before[k][1] - 1:+.1%} |"
                        for k in ("ms", "server")
                    )
                elif comparable:
                    trend = " — | — |"
                ms, server = result["ms"], result["server"]
                speedup = f"{result['speedup']:.2f}×"
                if len(pairs) > 1:
                    low, high = result["range"]
                    speedup += f" [{low:.2f}–{high:.2f}]"
                table.append(
                    f"| {title} | {phase} | {ms[0]:.1f} → {ms[1]:.1f} | {speedup} "
                    f"| {server[0]:.0f} → {server[1]:.0f} | {result['server_delta']:+.0f} |{trend}"
                )
        if len(table) > 2:
            lines.extend([*table, ""])
    scoreable = not errors and not data.get("failures") and config["rounds"] > 1
    if errors:
        lines += [
            "### Excluded comparisons",
            "",
            *(f"- {error}" for error in errors),
            "",
        ]
    elif outcomes and scoreable:
        score = [
            "### Targets ahead of the control",
            "",
            "Each count uses the paired median for one target and phase. Ties do not count. "
            "Check the ranges below for variation between rounds.",
            "",
            "| Candidate | Phase | Faster | Lower peak RSS | Both |"
            if retention
            else "| Candidate | Phase | Faster | Lower server RSS | Both |",
            "|---|---|---:|---:|---:|",
        ]
        for (title, phase), rows in outcomes.items():
            count = len(rows)
            faster = sum(time for time, _ in rows)
            smaller = sum(rss for _, rss in rows)
            both = sum(time and rss for time, rss in rows)
            score.append(
                f"| {title} | {phase} | {faster}/{count} | {smaller}/{count} | {both}/{count} |"
            )
        lines[start:start] = [*score, ""]
    if retention:
        lines[start:start] = retention_table(
            retention, origin, config["retention"]["idle_seconds"], scoreable
        )
    return "\n".join(lines), errors
