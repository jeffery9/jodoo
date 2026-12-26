#!/usr/bin/env python3
"""Generate self-contained SVG charts from every table in docs/BENCHMARK.md.

Pure Python standard library, deterministic output, no external fonts, images,
styles or scripts. Run `python3 scripts/bench_charts.py` after editing the tables.
"""
import html
import math
import pathlib
import re

ROOT = pathlib.Path(__file__).resolve().parent.parent
DOC = ROOT / "docs/BENCHMARK.md"
OUT = ROOT / "docs/charts"

PALETTE = {
    "jodoo": "#2563eb",
    "jodoo coalesced": "#2563eb",
    "jodoo durable-a": "#7c3aed",
    "jodoo-postgresql": "#2563eb",
    "jodoo-mem": "#2563eb",
    "jodoo-jdbc": "#0891b2",
    "Odoo": "#94a3b8",
    "Odoo 19": "#94a3b8",
    "Odoo coalesced": "#94a3b8",
    "Odoo durable-a": "#cbd5e1",
    "Before": "#94a3b8",
    "After": "#2563eb",
}
INK = "#0f172a"
MUTED = "#475569"
SOFT = "#94a3b8"
GRID = "#e2e8f0"


def esc(value):
    return html.escape(str(value), quote=True)


def nums(cell):
    return [float(x) for x in re.findall(r"\d+(?:\.\d+)?", cell)]


def parse_tables(text):
    lines = text.splitlines()
    tables = []
    i = 0
    while i < len(lines):
        if lines[i].startswith("|") and i + 1 < len(lines) and re.match(r"^\|[\s:|-]+\|$", lines[i + 1]):
            heading = ""
            for j in range(i - 1, -1, -1):
                if lines[j].startswith("#"):
                    heading = lines[j].lstrip("# ").strip()
                    break
            rows = []
            j = i + 2
            while j < len(lines) and lines[j].startswith("|"):
                rows.append([c.strip() for c in lines[j].strip().strip("|").split("|")])
                j += 1
            tables.append({"heading": heading, "start": i, "end": j - 1, "rows": rows})
            i = j
        else:
            i += 1
    return tables


def ticks(scale, lo, hi):
    if scale == "log":
        return [0.1, 1.0, 10.0, 100.0, 1000.0]
    step = 1.0
    while (hi - lo) / step > 6:
        step *= 2 if (hi - lo) / step < 12 else 5
    out = []
    v = 0.0
    while v <= hi + 1e-9:
        out.append(v)
        v += step
    return out or [0.0, hi]


def chart(title, subtitle, specs, scale="linear", notes=(), filename="chart.svg"):
    """specs: list of (row_label, [(series_name, value), ...], speedup_label)."""
    x0, x1 = 320.0, 940.0
    values = [v for _, series, _ in specs for _, v in series if v > 0]
    hi = max(values) if values else 1.0
    lo = 0.1 if scale == "log" else 0.0
    if scale == "log":
        hi = 10.0 ** math.ceil(math.log10(hi))
        xmin = math.log10(lo)
        xmax = math.log10(hi)
        pos = lambda v: x0 + (math.log10(max(v, lo)) - xmin) / (xmax - xmin) * (x1 - x0)
    else:
        hi = hi * 1.12
        pos = lambda v: x0 + (v / hi) * (x1 - x0)

    series_names = list(dict.fromkeys(name for _, series, _ in specs for name, _ in series))
    bar_h, gap, pad = 12, 4, 14
    row_h = pad + len(series_names) * (bar_h + gap) + 8
    top = 140
    bottom = top + len(specs) * row_h + 10
    height = bottom + 26 * len(notes) + 30
    width = 1120

    out = [
        f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {width} {height}" width="{width}" height="{height}" role="img" aria-label="{esc(title)}">',
        '<rect width="100%" height="100%" fill="#ffffff"/>',
        f'<text x="32" y="40" font-family="sans-serif" font-size="21" font-weight="bold" fill="{INK}">{esc(title)}</text>',
        f'<text x="32" y="64" font-family="monospace" font-size="12" fill="{MUTED}">{esc(subtitle)}</text>',
    ]
    lx = 32
    for name in series_names:
        color = PALETTE.get(name, "#2563eb")
        out.append(f'<rect x="{lx}" y="78" width="12" height="12" rx="2" fill="{color}"/>')
        out.append(f'<text x="{lx + 18}" y="88" font-family="monospace" font-size="11" fill="{MUTED}">{esc(name)}</text>')
        lx += 30 + len(name) * 7.2
    out.append(f'<text x="988" y="88" font-family="monospace" font-size="11" fill="{MUTED}">speedup</text>')

    for t in ticks(scale, lo, hi):
        x = pos(t)
        label = f"{t:g}"
        out.append(f'<line x1="{x:.1f}" y1="108" x2="{x:.1f}" y2="{bottom:.1f}" stroke="{GRID}" stroke-width="1"/>')
        out.append(f'<text x="{x:.1f}" y="102" font-family="monospace" font-size="11" fill="{SOFT}" text-anchor="middle">{label}</text>')
    out.append(f'<text x="{x1 + 22:.1f}" y="102" font-family="monospace" font-size="11" fill="{SOFT}">ms</text>')

    for idx, (label, series, speedup) in enumerate(specs):
        label = label.replace("`", "")
        y = top + idx * row_h
        out.append(f'<text x="306" y="{y + 17:.1f}" font-family="monospace" font-size="12" fill="#334155" text-anchor="end">{esc(label)}</text>')
        for sidx, (name, value) in enumerate(series):
            by = y + pad + sidx * (bar_h + gap)
            bx = pos(value)
            color = PALETTE.get(name, "#2563eb")
            out.append(f'<rect x="{x0:.1f}" y="{by:.1f}" width="{max(2.0, bx - x0):.1f}" height="{bar_h}" rx="2" fill="{color}"/>')
            out.append(f'<text x="{bx + 6:.1f}" y="{by + 10:.1f}" font-family="monospace" font-size="10" fill="{INK}">{value:g}</text>')
        if speedup:
            out.append(f'<text x="988" y="{y + row_h / 2 + 4:.1f}" font-family="monospace" font-size="11" fill="{INK}">{esc(speedup)}</text>')
        if idx < len(specs) - 1:
            out.append(f'<line x1="32" y1="{y + row_h - 2:.1f}" x2="{width - 32}" y2="{y + row_h - 2:.1f}" stroke="{GRID}" stroke-width="1" stroke-dasharray="3 3"/>')

    for nidx, note in enumerate(notes):
        out.append(f'<text x="32" y="{bottom + 22 + nidx * 22:.1f}" font-family="monospace" font-size="11" fill="{MUTED}">{esc(note)}</text>')
    out.append('</svg>')
    return "\n".join(out) + "\n"


def env_topology():
    width, height = 1120, 430
    out = [
        f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {width} {height}" width="{width}" height="{height}" role="img" aria-label="Benchmark environment topology">',
        '<rect width="100%" height="100%" fill="#ffffff"/>',
        f'<text x="32" y="40" font-family="sans-serif" font-size="21" font-weight="bold" fill="{INK}">Benchmark environment topology (section 1)</text>',
        f'<text x="32" y="64" font-family="monospace" font-size="12" fill="{MUTED}">macOS 26.6.2, Apple M5 Pro, OpenJDK 17.0.4.1, Docker 29.8.2 (OrbStack); 300 rows per model, HTTP/1.1 JSON-RPC</text>',
        f'<text x="32" y="88" font-family="monospace" font-size="12" fill="{MUTED}">Shared logical model x_benchmark.item (x_name char, x_amount integer, x_state selection open/done)</text>',
    ]
    boxes = [
        (32, 130, 250, 96, "jodoo-mem", "MemoryStore", "port 8190, /jsonrpc", "#2563eb"),
        (32, 260, 250, 96, "jodoo-postgresql", "JdbcStore", "port 8193, /jsonrpc", "#0891b2"),
        (380, 130, 250, 96, "benchmark driver", "scripts/bench_vs_odoo.py", "300 rows, 20 iters, direct", "#7c3aed"),
        (380, 260, 250, 96, "PostgreSQL 16", "jodoo-bench-pg", "127.0.0.1:8192 / bench", "#0891b2"),
        (820, 130, 268, 96, "Odoo 19", "19.0-20261102", "port 8191, /web/dataset/call_kw", "#94a3b8"),
        (820, 260, 268, 96, "PostgreSQL 16", "jodoo-bench-odoo-db", "odoo19bench, sync_commit=on", "#94a3b8"),
    ]
    for x, y, w, h, title, sub, meta, color in boxes:
        out.append(f'<rect x="{x}" y="{y}" width="{w}" height="{h}" rx="6" fill="#f8fafc" stroke="{color}" stroke-width="2"/>')
        out.append(f'<rect x="{x}" y="{y}" width="6" height="{h}" rx="3" fill="{color}"/>')
        out.append(f'<text x="{x + 18}" y="{y + 28}" font-family="monospace" font-size="14" font-weight="bold" fill="{INK}">{esc(title)}</text>')
        out.append(f'<text x="{x + 18}" y="{y + 52}" font-family="monospace" font-size="12" fill="{MUTED}">{esc(sub)}</text>')
        out.append(f'<text x="{x + 18}" y="{y + 76}" font-family="monospace" font-size="11" fill="{SOFT}">{esc(meta)}</text>')

    arrows = [
        (380, 178, 282, 178, "JSON-RPC"),
        (630, 178, 820, 178, "HTTP/JSON-RPC + session_id"),
        (282, 308, 380, 308, "JDBC 42.7.4"),
        (954, 226, 954, 260, "SQL"),
    ]
    out.append('<defs><marker id="arrow" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="6" markerHeight="6" orient="auto-start-reverse"><path d="M 0 0 L 10 5 L 0 10 z" fill="#94a3b8"/></marker></defs>')
    for x1, y1, x2, y2, label in arrows:
        out.append(f'<line x1="{x1}" y1="{y1}" x2="{x2}" y2="{y2}" stroke="{SOFT}" stroke-width="2" marker-end="url(#arrow)"/>')
        if abs(y2 - y1) < 1:
            out.append(f'<text x="{(x1 + x2) / 2:.1f}" y="{y1 - 8}" font-family="monospace" font-size="10" fill="{MUTED}" text-anchor="middle">{esc(label)}</text>')
        else:
            out.append(f'<text x="{x1 + 8}" y="{(y1 + y2) / 2 + 4:.1f}" font-family="monospace" font-size="10" fill="{MUTED}">{esc(label)}</text>')
    out.append(f'<text x="32" y="390" font-family="monospace" font-size="11" fill="{MUTED}">jodoo-postgresql and Odoo 19 use separate PostgreSQL 16 containers on the same host; jodoo-mem is an in-memory reference only.</text>')
    out.append(f'<text x="32" y="412" font-family="monospace" font-size="11" fill="{MUTED}">Generated from docs/BENCHMARK.md section 1 by scripts/bench_charts.py; no external resources.</text>')
    out.append('</svg>')
    return "\n".join(out) + "\n"

def build():
    text = DOC.read_text(encoding="utf-8")
    tables = parse_tables(text)
    assert len(tables) == 8, f"expected 8 tables, found {len(tables)}"
    if not OUT.is_dir():
        OUT.mkdir(parents=True, exist_ok=True)
    generated = {}

    # Table 0: environment topology
    generated[0] = ("docs/charts/benchmark-env.svg", "Benchmark environment topology", env_topology())

    # Table 1: equal-durable baseline
    rows = [r for r in tables[1]["rows"]]
    specs = []
    for r in rows:
        jv, ov = nums(r[1]), nums(r[2])
        specs.append((r[0], [("jodoo coalesced", jv[0]), ("Odoo coalesced", ov[0]),
                             ("jodoo durable-a", jv[1]), ("Odoo durable-a", ov[1])],
                      f"{r[3]} / {r[4]}"))
    svg = chart("Equal-durable fair DB comparison (section 3.1)",
                "Median ms, synchronous_commit=on on both PostgreSQL 16 instances; two 10-round aggregates",
                specs, notes=(
                    "Shared ~1.0-1.2 ms WAL fsync floor caps create_single and unlink_batch_10 at ~2.3-3.7x.",
                    "Generated from docs/BENCHMARK.md section 3.1 by scripts/bench_charts.py."))
    generated[1] = ("docs/charts/benchmark-equal-durable.svg", "Equal-durable fair DB comparison", svg)

    # Table 2: tuned profile
    specs = [(r[0], [("jodoo-postgresql", nums(r[1])[0]), ("Odoo 19", nums(r[2])[0])], r[3])
             for r in tables[2]["rows"]]
    svg = chart("Tuned PostgreSQL fair DB comparison (section 3.2)",
                "Five-trial median ms; jodoo-bench-pg synchronous_commit=off, Odoo default on",
                specs, notes=(
                    "All 8 operations >=10x (geometric mean 15.70x); tuned profile trades commit durability for speed.",
                    "Generated from docs/BENCHMARK.md section 3.2 by scripts/bench_charts.py."))
    generated[2] = ("docs/charts/benchmark-tuned.svg", "Tuned PostgreSQL fair DB comparison", svg)

    # Table 3: historical jodoo-mem reference
    specs = [(r[0], [("jodoo-mem", nums(r[1])[0]), ("jodoo-jdbc", nums(r[2])[0]),
                     ("Odoo 19", nums(r[3])[0])], "")
             for r in tables[3]["rows"]]
    svg = chart("Historical jodoo-mem reference, non-authoritative (section 4)",
                "Median ms after R13 JDBC optimizations; jodoo-mem is in-memory and not durable",
                specs, notes=(
                    "jodoo-jdbc remained ~2.8x slower on unlink_batch_10 before the cascading optimization.",
                    "Generated from docs/BENCHMARK.md section 4 by scripts/bench_charts.py."))
    generated[3] = ("docs/charts/benchmark-historical-mem.svg", "Historical jodoo-mem reference", svg)

    # Table 4: before/after R13 (log scale)
    specs = [(r[0], [("Before", nums(r[1])[0]), ("After", nums(r[2])[0])], r[3])
             for r in tables[4]["rows"]]
    svg = chart("R13 JDBC bootstrap fix, before vs after (section 4)",
                "Median ms, logarithmic horizontal scale; 45x-342x reduction in per-request JDBC latency",
                specs, scale="log", notes=(
                    "Log scale from 0.1 to 1000 ms; each label shows the exact measured median.",
                    "Generated from docs/BENCHMARK.md section 4 by scripts/bench_charts.py."))
    generated[4] = ("docs/charts/benchmark-r13-before-after.svg", "R13 JDBC bootstrap fix before/after", svg)

    # Table 5: JVM-only hot path
    specs = []
    for r in tables[5]["rows"]:
        before, after = nums(r[1])[0], sum(nums(r[2])) / len(nums(r[2]))
        specs.append((r[0], [("Before", before), ("After", after)], f"{before / after:.2f}x"))
    svg = chart("JVM-only steady-state RPC hot path (section 4)",
                "Median ms, 300 seeded rows, 5000 iterations (out-test/prof/Prof11.java)",
                specs, notes=(
                    "JVM-only RpcServer.handleJsonRpc timings; no HTTP transport or Odoo target.",
                    "After values are range midpoints from the table; exact ranges are recorded above.",
                    "Generated from docs/BENCHMARK.md section 4 by scripts/bench_charts.py."))
    generated[5] = ("docs/charts/benchmark-jvm-hotpath.svg", "JVM-only RPC hot path", svg)

    # Table 6: aligned aggregated medians 10x
    specs = [(r[0], [("jodoo-mem", nums(r[1])[0]), ("Odoo 19", nums(r[2])[0])], r[3])
             for r in tables[6]["rows"]]
    svg = chart("Aligned 10x reference medians, jodoo-mem vs Odoo 19 (section 4)",
                "20 rounds, 300 rows, directDispatch=true; geometric mean 21.14x, 8 of 8 operations >=10x",
                specs, notes=(
                    "Non-authoritative historical jodoo-mem run; see section 3 for the fair DB comparison.",
                    "Generated from docs/BENCHMARK.md section 4 by scripts/bench_charts.py."))
    generated[6] = ("docs/charts/benchmark-10x-mem.svg", "Aligned 10x reference medians", svg)

    # Table 7: parallel primitives chart is owned by scripts/bench_parallel.sh
    for idx, (rel, alt, content) in generated.items():
        path = ROOT / rel
        path.write_text(content, encoding="utf-8")
        print(f"wrote {rel}")

    # Embed one image reference immediately after each table (idempotent).
    lines = text.splitlines()
    out_lines = []
    links = {
        0: ("docs/charts/benchmark-env.svg", "Benchmark environment topology (section 1)"),
        1: ("docs/charts/benchmark-equal-durable.svg", "Equal-durable fair DB comparison (section 3.1)"),
        2: ("docs/charts/benchmark-tuned.svg", "Tuned PostgreSQL fair DB comparison (section 3.2)"),
        3: ("docs/charts/benchmark-historical-mem.svg", "Historical jodoo-mem reference (section 4)"),
        4: ("docs/charts/benchmark-r13-before-after.svg", "R13 JDBC bootstrap fix before/after (section 4)"),
        5: ("docs/charts/benchmark-jvm-hotpath.svg", "JVM-only RPC hot path before/after (section 4)"),
        6: ("docs/charts/benchmark-10x-mem.svg", "Aligned 10x reference medians (section 4)"),
        7: ("docs/benchmark-parallel.svg", "In-process parallel primitives, jodoo-only"),
    }
    insertions = {}
    current = parse_tables("\n".join(lines))
    assert len(current) == 8
    for i, tbl in enumerate(current):
        rel, alt = links[i]
        md = f"![{alt}](./{pathlib.Path(rel).relative_to('docs')})"
        j = tbl["end"] + 1
        while j < len(lines) and lines[j].strip() == "":
            j += 1
        if j < len(lines) and lines[j].strip() == md:
            continue
        insertions[tbl["end"]] = ["", md]
    for idx, line in enumerate(lines):
        out_lines.append(line)
        if idx in insertions:
            out_lines.extend(insertions[idx])
    new_text = "\n".join(out_lines).rstrip() + "\n"
    if new_text != text:
        DOC.write_text(new_text, encoding="utf-8")
        print("updated docs/BENCHMARK.md with chart references")


if __name__ == "__main__":
    build()
