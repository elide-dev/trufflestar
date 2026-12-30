# /// script
# requires-python = ">=3.11"
# dependencies = ["fonttools==4.69.1", "brotli==1.2.1"]
# ///
"""Draw the README graphics: the banner, the hot RSS chart and the stage diagram.

Run `uv run docs/charts/charts.py` from a checkout with the `banda` submodule, which
supplies the fonts and the Elide mark. `--check` fails if a committed file is stale.

Colour and type follow Elide's evidence-view guidance (elide-dev/components,
docs/design-guidance.md). The surroundings are a muted green-grey, data at rest is
grey-blue and green marks a result that improved, with an arrow as a second cue.
Geist sets the headline number, Google Sans Flex sets values, Inter sets text,
Instrument Sans sets titles and JetBrains Mono sets identifiers. The night blue,
cream and gold in the diagram come from the masthead in docs/trufflestar.svg.
"""

import argparse
import base64
import functools
import hashlib
import io
import json
import math
import os
from pathlib import Path
import re
from statistics import median
from xml.etree import ElementTree
from xml.sax.saxutils import escape

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
FONTS = ROOT / "banda/benchmarks/fonts"
MARK = ROOT / "banda/benchmarks/brand/elide-mark.svg"
MASTHEAD = ROOT / "docs/trufflestar.svg"
ROLES = {
    "display": (
        "Instrument Sans",
        "instrument-sans-latin-wght-normal.woff2",
        "2ee17598a98d8a59e4df8152d015bec9ab8e4d5672cc0ab42bef806b568e3971",
    ),
    "text": (
        "Inter",
        "inter-latin-wght-normal.woff2",
        "3100e775e8616cd2611beecfa23a4263d7037586789b43f035236a2e6fbd4c62",
    ),
    "headline": (
        "Geist",
        "geist-latin-wght-normal.woff2",
        "3e202996e48d06daec2a1e70414902897107df770d6330c4c599190fa3fa9831",
    ),
    "value": (
        "Google Sans Flex",
        "google-sans-flex-latin-wght-normal.woff2",
        "9ead904871ff1bf481d732ad46070aa0009933cda73d495c1dfe950137720aa2",
    ),
    "mono": (
        "JetBrains Mono",
        "jetbrains-mono-latin-wght-normal.woff2",
        "18be452724bfdc236c074ca94a249a7f41a86752c7d04ab258ce9ed5651f6a7e",
    ),
}
FALLBACK = {
    "display": "Inter, ui-sans-serif, system-ui, sans-serif",
    "text": "ui-sans-serif, system-ui, sans-serif",
    "headline": "Inter, ui-sans-serif, system-ui, sans-serif",
    "value": "Inter, ui-sans-serif, system-ui, sans-serif",
    "mono": "ui-monospace, SFMono-Regular, Menlo, monospace",
}
# Lightness in percent, chroma and hue, as written in the components tokens.
TOKENS = {
    "light": {
        "panel": (97.2, 0.006, 170),
        "sunk": (91.5, 0.01, 172),
        "line": (86, 0.012, 175),
        "ink": (27, 0.015, 220),
        "ink2": (37, 0.015, 215),
        "ink3": (45, 0.014, 210),
        "rest": (64, 0.032, 228),
        "improved": (62, 0.18, 148),
        "improved_ink": (46, 0.15, 148),
    },
    "dark": {
        "panel": (25.5, 0.013, 200),
        "sunk": (29.5, 0.014, 200),
        "line": (33.5, 0.014, 200),
        "ink": (90, 0.01, 180),
        "ink2": (81, 0.012, 190),
        "ink3": (71, 0.012, 195),
        "rest": (60, 0.03, 225),
        "improved": (84, 0.2, 152),
        "improved_ink": (86, 0.2, 155),
    },
}
# Masthead colours for the cells TruffleStar owns: fill, name, detail and star.
OWN = {
    "light": ("#10163a", "#f7f1e3", "#cfd0dc", "#f2b84b"),
    "dark": ("#2a3357", "#f7f1e3", "#c9cbe0", "#f2b84b"),
}
BODY = {"light": 450, "dark": 400}
W, NARROW, PAD = 960, 420, 36
SOURCE = "github.com/elide-dev/trufflestar"
EPOCH = "1798588800"


def oklch(lightness, chroma, hue):
    """An sRGB hex colour. Chroma is reduced until the colour fits the gamut."""

    def convert(c):
        a, b = c * math.cos(math.radians(hue)), c * math.sin(math.radians(hue))
        lab = lightness / 100
        l3 = (lab + 0.3963377774 * a + 0.2158037573 * b) ** 3
        m3 = (lab - 0.1055613458 * a - 0.0638541728 * b) ** 3
        s3 = (lab - 0.0894841775 * a - 1.2914855480 * b) ** 3
        return (
            4.0767416621 * l3 - 3.3077115913 * m3 + 0.2309699292 * s3,
            -1.2684380046 * l3 + 2.6097574011 * m3 - 0.3413193965 * s3,
            -0.0041960863 * l3 - 0.7034186147 * m3 + 1.7076147010 * s3,
        )

    rgb, low, high = convert(chroma), 0.0, chroma
    if not all(-1e-4 <= v <= 1 + 1e-4 for v in rgb):
        for _ in range(30):
            mid = (low + high) / 2
            if all(-1e-4 <= v <= 1 + 1e-4 for v in convert(mid)):
                low = mid
            else:
                high = mid
        rgb = convert(low)
    out = ""
    for v in rgb:
        v = min(max(v, 0), 1)
        v = 12.92 * v if v <= 0.0031308 else 1.055 * v ** (1 / 2.4) - 0.055
        out += f"{round(v * 255):02x}"
    return "#" + out


@functools.cache
def _font(role, weight):
    from fontTools.ttLib import TTFont
    from fontTools.varLib import instancer

    path = FONTS / ROLES[role][1]
    if hashlib.sha256(path.read_bytes()).hexdigest() != ROLES[role][2]:
        raise ValueError(f"Unexpected font file {path.name}")
    font = instancer.instantiateVariableFont(TTFont(path), {"wght": weight})
    tabular = {}
    if role == "value":
        table = font["GSUB"].table
        for record in table.FeatureList.FeatureRecord:
            if record.FeatureTag == "tnum":
                for index in record.Feature.LookupListIndex:
                    for sub in table.LookupList.Lookup[index].SubTable:
                        tabular.update(getattr(sub, "mapping", {}))
    return font.getBestCmap(), font["hmtx"].metrics, font["head"].unitsPerEm, tabular


def width(text, size, role="text", weight=450):
    cmap, hmtx, upem, tabular = _font(role, weight)
    total = 0
    for ch in text:
        glyph = cmap.get(ord(ch))
        if glyph is None:
            raise ValueError(f"{ROLES[role][0]} has no glyph for {ch!r}")
        total += hmtx[tabular.get(glyph, glyph)][0]
    return total * size / upem


def _subset(role, chars):
    from fontTools.subset import Options, Subsetter
    from fontTools.ttLib import TTFont

    font = TTFont(FONTS / ROLES[role][1])
    options = Options()
    options.flavor = "woff2"
    options.layout_features = ["kern", "tnum"]
    options.name_IDs = []
    options.notdef_outline = True
    sub = Subsetter(options)
    sub.populate(text="".join(sorted(set(chars) | {" "})))
    sub.subset(font)
    out = io.BytesIO()
    font.flavor = "woff2"
    font.save(out)
    return base64.b64encode(out.getvalue()).decode()


@functools.cache
def _mark():
    """The Elide hexagon: its gradient body and white ribbon."""
    source = MARK.read_text()
    paths = re.findall(r' d="([^"]+)"', source)
    box = re.search(r'viewBox="0 0 ([\d.]+) ([\d.]+)"', source)
    stops = re.findall(r'stop-color="(#[0-9a-f]{6})"', source)
    if len(paths) != 2 or not box or len(stops) != 2:
        raise ValueError("Unexpected Elide mark artwork")
    return paths, float(box[1]), float(box[2]), stops


def wrap(text, size, limit, role="text", weight=450):
    lines, line = [], ""
    for word in text.split(" "):
        trial = (line + " " + word).strip()
        if line and width(trial, size, role, weight) > limit:
            lines.append(line)
            line = word
        else:
            line = trial
    return lines + [line]


class Canvas:
    def __init__(self, theme, w=W):
        self.theme = theme
        self.w = w
        self.narrow = w < 600
        self.pad = 20 if self.narrow else PAD
        self.t = {k: oklch(*v) for k, v in TOKENS[theme].items()}
        self.body = BODY[theme]
        self.parts = []
        self.defs = []
        self.chars = {role: set() for role in ROLES}
        self.said = []

    def color(self, name):
        return self.t.get(name, name)

    def text(self, x, y, s, size, role="text", weight=None, fill="ink", anchor="start"):
        if size < 12:
            raise ValueError("Nothing is set below 12 px")
        weight = weight or self.body
        self.chars[role].update(s)
        self.parts.append(
            f'<text x="{x:.1f}" y="{y:.1f}" class="{role[0]}" font-size="{size:g}" '
            f'font-weight="{weight}" fill="{self.color(fill)}" text-anchor="{anchor}">'
            f"{escape(s)}</text>"
        )
        return width(s, size, role, weight)

    def rect(self, x, y, w, h, fill, rx=0, stroke=None):
        extra = f' stroke="{self.color(stroke)}"' if stroke else ""
        self.parts.append(
            f'<rect x="{x:.1f}" y="{y:.1f}" width="{w:.1f}" height="{h:.1f}" '
            f'rx="{rx:g}" fill="{self.color(fill)}"{extra}/>'
        )

    def bar(self, x, y, w, h, fill, opacity=1, r=3):
        """Square at the baseline, a small radius at the data end."""
        self.parts.append(
            f'<path d="M{x:.1f},{y:.1f}H{x + w - r:.1f}a{r:g},{r:g} 0 0 1 {r:g},{r:g}'
            f'V{y + h - r:.1f}a{r:g},{r:g} 0 0 1 {-r:g},{r:g}H{x:.1f}Z" '
            f'fill="{self.color(fill)}" fill-opacity="{opacity:g}"/>'
        )

    def line(self, x1, y1, x2, y2, stroke, w=1):
        self.parts.append(
            f'<line x1="{x1:.1f}" y1="{y1:.1f}" x2="{x2:.1f}" y2="{y2:.1f}" '
            f'stroke="{self.color(stroke)}" stroke-width="{w:g}"/>'
        )

    def dot(self, x, y, r, fill):
        self.parts.append(
            f'<circle cx="{x:.1f}" cy="{y:.1f}" r="{r:g}" fill="{self.color(fill)}" '
            f'stroke="{self.t["panel"]}" stroke-width=".8"/>'
        )

    def stroke(self, d, color, w):
        self.parts.append(
            f'<path d="{d}" fill="none" stroke="{self.color(color)}" stroke-width="{w:g}" '
            'stroke-linecap="round" stroke-linejoin="round"/>'
        )

    def arrow(self, x, y, size, kind, color):
        """A drawn arrow, so no platform substitutes a font. Returns its extent.

        down sits on the text baseline y. right and flow are centred on y, and flow
        points down in a narrow drawing.
        """
        if kind == "down":
            half, top, bottom = size * 0.24, y - size * 0.7, y - size * 0.02
            cx = x + half
            self.stroke(
                f"M{cx:.1f},{top:.1f}V{bottom:.1f}M{cx - half:.1f},{bottom - half:.1f}"
                f"L{cx:.1f},{bottom:.1f}L{cx + half:.1f},{bottom - half:.1f}",
                color,
                size * 0.11,
            )
            return 2 * half
        half = size * 0.3
        if kind == "flow" and self.narrow:
            self.stroke(
                f"M{x:.1f},{y - size / 2:.1f}v{size:.1f}m{-half:.1f},{-half:.1f}"
                f"l{half:.1f},{half:.1f}l{half:.1f},{-half:.1f}",
                color,
                1.4,
            )
            return size
        self.stroke(
            f"M{x:.1f},{y:.1f}h{size:.1f}m{-half:.1f},{-half:.1f}"
            f"l{half:.1f},{half:.1f}l{-half:.1f},{half:.1f}",
            color,
            1.4 if kind == "flow" else max(size * 0.09, 1),
        )
        return size

    def star(self, cx, cy, r, fill):
        """The four-pointed star of the masthead."""
        k = r * 0.16
        self.parts.append(
            f'<path d="M{cx:.1f},{cy - r:.1f}Q{cx + k:.1f},{cy - k:.1f} {cx + r:.1f},{cy:.1f}'
            f"Q{cx + k:.1f},{cy + k:.1f} {cx:.1f},{cy + r:.1f}"
            f"Q{cx - k:.1f},{cy + k:.1f} {cx - r:.1f},{cy:.1f}"
            f'Q{cx - k:.1f},{cy - k:.1f} {cx:.1f},{cy - r:.1f}Z" fill="{self.color(fill)}"/>'
        )

    def mark(self, x, y, height):
        paths, vw, vh, stops = _mark()
        self.defs.append(
            f'<linearGradient id="elide" x1="0" y1="{vh:g}" x2="0" y2="0" '
            f'gradientUnits="userSpaceOnUse"><stop stop-color="{stops[0]}"/>'
            f'<stop offset="1" stop-color="{stops[1]}"/></linearGradient>'
        )
        scale = height / vh
        self.parts.append(
            f'<g transform="translate({x:.1f},{y:.1f}) scale({scale:.5f})">'
            f'<path fill="url(#elide)" d="{paths[0]}"/><path fill="#ffffff" d="{paths[1]}"/></g>'
        )
        return vw * scale

    def document(self, height, title):
        faces, classes = [], []
        for role, (family, _, _) in ROLES.items():
            if self.chars[role]:
                faces.append(
                    f"@font-face{{font-family:'{family} Chart';font-weight:100 900;"
                    f"src:url(data:font/woff2;base64,{_subset(role, self.chars[role])}) "
                    "format('woff2')}"
                )
                classes.append(f".{role[0]}{{font-family:'{family} Chart',{FALLBACK[role]}}}")
        style = "".join(faces + classes) + ".v{font-variant-numeric:tabular-nums}"
        svg = (
            '<svg xmlns="http://www.w3.org/2000/svg" '
            f'width="{self.w}" height="{height:.0f}" viewBox="0 0 {self.w} {height:.0f}" '
            'role="img" aria-labelledby="t d">\n'
            f'<title id="t">{escape(title)}</title>\n'
            f'<desc id="d">{escape(" ".join(self.said))}</desc>\n'
            f"<style>{style}</style>\n<defs>{''.join(self.defs)}</defs>\n"
            f'<rect x=".5" y=".5" width="{self.w - 1}" height="{height - 1:.0f}" rx="8" '
            f'fill="{self.t["panel"]}" stroke="{self.t["line"]}"/>\n'
            + "\n".join(self.parts)
            + "\n</svg>\n"
        )
        ElementTree.fromstring(svg)
        return svg


def header(cv, title, scope, key):
    """Title, one scope line and a key of (label, draw) pairs. Returns the next y."""
    pad, right = cv.pad, cv.w - cv.pad
    y = 40 if cv.narrow else 47
    cv.text(pad, y, title, 18 if cv.narrow else 21, "display", 600)
    cv.said.append(f"{title}. {scope}.")
    y += 4 if cv.narrow else 5
    for part in wrap(scope, 13, right - pad, "text", cv.body):
        y += 18
        cv.text(pad, y, part.removeprefix("· "), 13, "text", cv.body, "ink2")
    used = sum(18 + width(label, 13, "text", 500) for label, _ in key) + 20 * (len(key) - 1)
    if cv.narrow:
        y += 25
        x, ky = pad, y
    else:
        x, ky = right - used, 46
        if pad + width(title, 21, "display", 600) + 24 > x:
            raise ValueError(f"The title does not fit: {title}")
    for label, draw in key:
        draw(x, ky)
        x += 18 + cv.text(x + 18, ky, label, 13, "text", 500, "ink2") + 20
    return y + (16 if cv.narrow else 22)


def footer(cv, y, note):
    """A rule, one hint that prevents a misreading, the Elide mark and the source."""
    pad, right = cv.pad, cv.w - cv.pad
    cv.line(pad, y, right, y, "line")
    cv.said.append(note)
    if cv.narrow:
        y += 23
        for part in wrap(note, 12.5, right - pad, "text", cv.body):
            cv.text(pad, y, part, 12.5, "text", cv.body, "ink3")
            y += 18
        y += 8
        mw = cv.mark(pad, y - 13, 17)
        cv.text(pad + mw + 8, y, SOURCE, 12, "mono", 400, "ink3")
        return y + 20
    y += 30
    mw = cv.mark(pad, y - 14, 18)
    used = cv.text(pad + mw + 10, y, note, 12.5, "text", cv.body, "ink3")
    if pad + mw + 10 + used + 24 > right - width(SOURCE, 12, "mono", 400):
        raise ValueError(f"The hint does not fit: {note}")
    cv.text(right, y, SOURCE, 12, "mono", 400, "ink3", "end")
    return y + 22


# --- Hot RSS with a heap limit ---------------------------------------------------------


def heap_samples(file):
    """Paired runs of the edit loop with the same heap limit on both Bazel servers."""
    data = json.loads(file.read_text())
    if (
        data["stock"]["version"] != "bazel 9.4.0"
        or data["banda"]["version"] != "bazel 9.4.0-trufflestar.9"
        or data["heap"] != "-Xmx512m"
        or data["cycles"] != 30
        or len(data["trials"]) != 3
    ):
        raise ValueError(f"Unexpected comparison in {file.name}")
    lanes = {}
    for lane in ("stock", "banda"):
        for trial in data["trials"]:
            record = trial[lane]
            if (
                not 0 <= record["gc_count_before"] < record["gc_count_after"]
                or record["idle_ns"] < 12_000_000_000
            ):
                raise ValueError("Expected a confirmed GC and a full idle interval")
        lanes[lane] = [t[lane]["rss_after_idle"] / 2**20 for t in data["trials"]]
        if not math.isclose(median(lanes[lane]), data["median_hot_mib"][lane], rel_tol=1e-9):
            raise ValueError("The published summary differs from its samples")
    for trial in data["trials"]:
        a, b = trial["stock"], trial["banda"]
        if a["outputs_sha256"] != b["outputs_sha256"] or a["max_heap"] != b["max_heap"]:
            raise ValueError("The two servers must match in output and heap limit")
    return lanes


def swarm(xs, r, limit):
    """Offsets that keep overlapping runs apart without moving them along the axis."""
    placed, out = [], [0.0] * len(xs)
    step = r * 0.95
    for index, x in sorted(enumerate(xs), key=lambda item: item[1]):
        offsets = [0.0]
        for k in range(1, int(limit / step) + 1):
            offsets += [k * step, -k * step]
        for dy in offsets:
            if all((x - px) ** 2 + (dy - py) ** 2 >= (1.9 * r) ** 2 for px, py in placed):
                break
        else:
            dy = 0.0
        placed.append((x, dy))
        out[index] = dy
    return out


def hot_rss(theme, lanes, w=W):
    cv = Canvas(theme, w)
    runs = len(lanes["banda"])
    key = [
        ("Banda Preview 9", lambda x, y: cv.rect(x, y - 10.5, 11, 11, "improved", 2)),
        ("Bazel 9.4.0", lambda x, y: cv.rect(x, y - 10.5, 11, 11, "rest", 2)),
    ]
    y = header(
        cv,
        "Bazel server memory, 512 MiB heap limit",
        f"Whole server process · TruffleCEL edit loop · macOS ARM64 · {runs} paired runs "
        "of 30 cycles · Lower is better",
        key,
    )
    before, after = (median(lanes[k]) for k in ("stock", "banda"))
    lower = sum(b < a for a, b in zip(lanes["stock"], lanes["banda"], strict=True))
    change = f"{1 - after / before:.1%}"
    caption = f"median hot RSS, lower in {lower} of {runs} runs"

    # The one large figure, then the two readings meeting at an arrow.
    y += 34
    size = 27 if cv.narrow else 31
    ink = "improved_ink"
    x = cv.pad + cv.arrow(cv.pad, y, size - 1, "down", ink) + 5
    x += cv.text(x, y, change, size, "headline", 500, ink) + 18
    x += cv.text(x, y, f"{before:.1f}", 15, "value", cv.body, "ink2") + 5
    x += cv.arrow(x, y - 5, 12, "right", "ink3") + 5
    x += cv.text(x, y, f"{after:.1f}", 15, "value", 600) + 3
    x += cv.text(x, y, "MiB", 13.5, "text", cv.body, "ink2")
    if cv.narrow:
        y += 24
        cv.text(cv.pad, y, caption, 13, "text", cv.body, "ink2")
    else:
        cv.text(x + 24, y, caption, 13, "text", cv.body, "ink2")
    cv.said.append(
        f"Median hot RSS was {after:.1f} MiB with Banda and {before:.1f} MiB with "
        f"Bazel 9.4.0, {change} lower."
    )

    # Banda is the top bar. Grid lines and ticks start from zero.
    y += 24
    label = 50
    x0, x1 = cv.pad + label, cv.w - cv.pad - (10 if cv.narrow else 30)
    height, gap = 22, 10
    bottom = y + 8 + 2 * height + gap + 8
    limit = max(v for values in lanes.values() for v in values) * 1.04
    scale = (x1 - x0) / limit
    step = 200 if cv.narrow else 100
    for value in range(0, int(limit) + 1, step):
        gx = x0 + value * scale
        cv.line(gx, y, gx, bottom, "sunk" if value else "line")
        half = cv.text(gx, bottom + 17, str(value), 12, "value", cv.body, "ink3", "middle") / 2
    cv.text(gx + half + 4, bottom + 17, "MiB", 12, "text", cv.body, "ink3")
    for j, lane in enumerate(("banda", "stock")):
        color = "rest" if j else "improved"
        by = y + 8 + j * (height + gap)
        cv.text(cv.pad, by + 15.5, "Bazel" if j else "Banda", 13.5, "text",
                cv.body if j else 600, "ink2" if j else "ink")
        cv.bar(x0, by, median(lanes[lane]) * scale, height, color, 0.5)
        xs = [v * scale for v in lanes[lane]]
        for v, dy in zip(xs, swarm(xs, 3, 7), strict=True):
            cv.dot(x0 + v, by + height / 2 + dy, 3, color)
        cv.said.append(
            f"{'Bazel' if j else 'Banda'} runs: "
            + ", ".join(f"{v:.1f}" for v in lanes[lane])
            + " MiB."
        )
    y = bottom + 17 + 22
    note = "Hot RSS is the whole Bazel server 12 seconds after a confirmed GC. Dots mark each run."
    return cv.document(footer(cv, y, note), "Bazel server hot RSS with a 512 MiB heap limit")


# --- Where TruffleStar runs ------------------------------------------------------------

STAGES = ("Parse and resolve", "Run as Truffle nodes", "Values and host APIs")
MODES = (
    (
        "Inside Bazel",
        "Banda Preview 9",
        (
            (False, "Bazel", "Parser, resolver, binder"),
            (True, "TruffleStar", "Every function body"),
            (False, "Bazel", "Labels, providers, depsets"),
        ),
    ),
    (
        "Standalone",
        "CLI, debugger, library",
        (
            (True, "TruffleStar", "PEG frontend and lowering"),
            (True, "TruffleStar", "The whole program"),
            (False, "Package host", "load, glob and filegroup"),
        ),
    ),
)


def cell(cv, x, y, w, h, own, name, detail):
    fill, name_ink, detail_ink, gold = OWN[cv.theme]
    if own:
        cv.rect(x, y, w, h, fill, 7)
        cv.star(x + 21, y + 21.5, 7.5, gold)
        cv.text(x + 35, y + 26, name, 13.5, "text", 600, name_ink)
    else:
        cv.rect(x + 0.5, y + 0.5, w - 1, h - 1, "panel", 7, "rest")
        cv.text(x + 14, y + 26, name, 13.5, "text", 600, "ink")
    if width(detail, 12.5, "text", cv.body) > w - 28:
        raise ValueError(f"The detail does not fit: {detail}")
    cv.text(x + 14, y + 46, detail, 12.5, "text", cv.body, detail_ink if own else "ink2")


def stages(theme, w=W):
    cv = Canvas(theme, w)
    fill, _, _, gold = OWN[theme]

    def own_key(x, y):
        cv.rect(x - 2, y - 12, 15, 15, fill, 3.5)
        cv.star(x + 5.5, y - 4.5, 5, gold)

    key = [
        ("TruffleStar", own_key),
        ("Bazel or your host", lambda x, y: cv.rect(x, y - 11, 11, 11, "panel", 2.5, "rest")),
    ]
    y = header(cv, "Where TruffleStar runs", "Who handles each stage of a Starlark program", key)
    pad, right = cv.pad, cv.w - cv.pad
    for mode, where, cells in MODES:
        cv.said.append(
            f"{mode} ({where}): "
            + ", then ".join(f"{name} handles {stage.lower()} ({detail})"
                             for stage, (_, name, detail) in zip(STAGES, cells, strict=True))
            + "."
        )
    if cv.narrow:
        h, gap = 58, 26
        for mode, where, cells in MODES:
            y += 22
            used = cv.text(pad, y, mode, 14, "text", 600)
            cv.text(pad + used + 8, y, where, 12.5, "text", cv.body, "ink3")
            y += 12
            for i, (own, name, detail) in enumerate(cells):
                if i:
                    cv.arrow(cv.w / 2, y - gap / 2, 12, "flow", "ink3")
                cell(cv, pad, y, right - pad, h, own, name, detail)
                cv.text(right - 14, y + 26, STAGES[i], 12, "text", cv.body,
                        OWN[theme][2] if own else "ink3", "end")
                y += h + gap
            y -= gap - 8
        y += 14
    else:
        label, gap, h = 146, 34, 62
        cw = (right - pad - label - 2 * gap) / 3
        y += 22
        for i, stage in enumerate(STAGES):
            cv.text(pad + label + i * (cw + gap) + 14, y, stage, 12.5, "text", 500, "ink3")
        y += 14
        for mode, where, cells in MODES:
            cv.text(pad, y + 27, mode, 14, "text", 600)
            cv.text(pad, y + 46, where, 12.5, "text", cv.body, "ink3")
            for i, (own, name, detail) in enumerate(cells):
                x = pad + label + i * (cw + gap)
                if i:
                    cv.arrow(x - gap + 10, y + h / 2, gap - 20, "flow", "ink3")
                cell(cv, x, y, cw, h, own, name, detail)
            y += h + 14
        y += 12
    note = "Inside Bazel, caching and invalidation stay with Skyframe."
    return cv.document(footer(cv, y, note), "Where TruffleStar runs")


# --- Banner ----------------------------------------------------------------------------


def banner(top=36, height=470):
    """The masthead artwork as a shorter strip without lettering, for the README."""
    svg = re.sub(r"<style>.*?</style>\n?", "", MASTHEAD.read_text(), flags=re.S)
    edits = (
        (r"<text .*</text>\n?", ""),
        (r'<rect width="1600" height="680" fill="url\(#shade\)"/>\n?', ""),
        (r'<desc id="desc">[^<]*</desc>',
         '<desc id="desc">A bushlark sings from a bamboo post above rice terraces at dusk, '
         "under a bright four-pointed star.</desc>"),
        (r'width="1600" height="680" viewBox="0 0 1600 680"',
         f'width="1600" height="{height}" viewBox="0 {top} 1600 {height}"'),
        (r'(<clipPath id="card"><rect) width="1600" height="680"',
         rf'\1 y="{top}" width="1600" height="{height}"'),
        (r'<rect x="18" y="18" width="1564" height="644"',
         f'<rect x="18" y="{top + 18}" width="1564" height="{height - 36}"'),
    )
    for pattern, replacement in edits:
        svg, count = re.subn(pattern, replacement, svg)
        if count != 1:
            raise ValueError(f"Unexpected masthead artwork at {pattern}")
    ElementTree.fromstring(svg)
    return svg


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--check", action="store_true", help="fail if a file is stale")
    args = parser.parse_args()
    os.environ["SOURCE_DATE_EPOCH"] = EPOCH
    lanes = heap_samples(HERE / "heap-512.json")
    files = {"../trufflestar-banner.svg": banner()}
    for suffix, w in (("", W), ("-narrow", NARROW)):
        for theme in ("light", "dark"):
            files[f"hot-rss{suffix}-{theme}.svg"] = hot_rss(theme, lanes, w)
            files[f"stages{suffix}-{theme}.svg"] = stages(theme, w)
    for name, svg in files.items():
        path = (HERE / name).resolve()
        if args.check:
            if not path.exists() or path.read_text() != svg:
                raise SystemExit(f"Stale graphic {path.relative_to(ROOT)}")
        else:
            path.write_text(svg)


if __name__ == "__main__":
    main()
