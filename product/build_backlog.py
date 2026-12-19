#!/usr/bin/env python3
"""Build product/BACKLOG.md from product/backlog.src and validate it.

Usage: python3 -I product/build_backlog.py [--check]
--check validates and exits non-zero on problems without writing the file.
"""
import re
import sys
from collections import Counter, OrderedDict
from pathlib import Path

HERE = Path(__file__).resolve().parent
SRC = HERE / "backlog.src"
OUT = HERE / "BACKLOG.md"

MILESTONES = OrderedDict([
    ("M0", "Foundations: the stack builds and ships an APK"),
    ("M1", "Drawn route: import a route and follow it with voice. Replaces the fork for daily use"),
    ("M2", "Driving essentials: search, free navigation, speed and camera alerts, four languages, terms"),
    ("M3", "Live: traffic, faster-route prompt, incident reports and confirmations"),
    ("M4", "Car and voice: Android Auto, voice packs, share ETA, planned drives"),
    ("M5", "Offline: map packs and on-device routing"),
    ("M6", "Scale: crowdsourced traffic, iOS, optional accounts"),
])
PRIORITIES = {"P0": "must have for the milestone", "P1": "should have", "P2": "nice to have"}
EFFORTS = {"S": "up to 2 days", "M": "3 to 5 days", "L": "1 to 2 weeks"}
ID_RE = re.compile(r"^[A-Z][A-Z0-9]*-\d{2}$")


def parse():
    epics = OrderedDict()
    stories = []
    errors = []
    for n, raw in enumerate(SRC.read_text(encoding="utf-8").splitlines(), 1):
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        parts = [p.strip() for p in line.split("|")]
        if line.startswith("@"):
            if len(parts) != 3:
                errors.append(f"line {n}: epic needs 3 fields")
                continue
            epics[parts[0][1:].strip()] = (parts[1], parts[2])
            continue
        if len(parts) != 7:
            errors.append(f"line {n}: story needs 7 fields, got {len(parts)}")
            continue
        sid, ms, prio, effort, title, deps, done = parts
        stories.append({
            "id": sid, "ms": ms, "prio": prio, "effort": effort, "title": title,
            "deps": [d.strip() for d in deps.split(",") if d.strip()], "done": done, "line": n,
        })
    return epics, stories, errors


def validate(epics, stories):
    errors = []
    ids = Counter(s["id"] for s in stories)
    by_id = {s["id"]: s for s in stories}
    order = list(MILESTONES)
    for s in stories:
        where = f"{s['id']} (line {s['line']})"
        if not ID_RE.match(s["id"]):
            errors.append(f"{where}: bad id")
        if ids[s["id"]] > 1:
            errors.append(f"{where}: duplicate id")
        if s["id"].split("-")[0] not in epics:
            errors.append(f"{where}: unknown epic")
        if s["ms"] not in MILESTONES:
            errors.append(f"{where}: unknown milestone {s['ms']}")
        if s["prio"] not in PRIORITIES:
            errors.append(f"{where}: unknown priority {s['prio']}")
        if s["effort"] not in EFFORTS:
            errors.append(f"{where}: unknown effort {s['effort']}")
        if not s["title"] or not s["done"]:
            errors.append(f"{where}: empty title or acceptance check")
        for d in s["deps"]:
            if d not in by_id:
                errors.append(f"{where}: dependency {d} does not exist")
            elif s["ms"] in MILESTONES and by_id[d]["ms"] in MILESTONES \
                    and order.index(by_id[d]["ms"]) > order.index(s["ms"]):
                errors.append(f"{where}: depends on {d}, planned later ({by_id[d]['ms']} after {s['ms']})")
            elif s["prio"] == "P0" and by_id[d]["prio"] != "P0" and by_id[d]["ms"] == s["ms"]:
                errors.append(f"{where}: P0 depends on {d}, which is {by_id[d]['prio']} in the same milestone")
    # dependency cycles
    state = {}

    def visit(sid, path):
        if state.get(sid) == 2:
            return
        if state.get(sid) == 1:
            errors.append("dependency cycle: " + " -> ".join(path + [sid]))
            return
        state[sid] = 1
        for d in by_id.get(sid, {}).get("deps", []):
            if d in by_id:
                visit(d, path + [sid])
        state[sid] = 2

    for s in stories:
        visit(s["id"], [])
    return errors


def cell(text):
    return text.replace("|", "\\|")


def render(epics, stories):
    out = []
    w = out.append
    w("# Drawnway 2: product backlog")
    w("")
    w("Generated from `backlog.src` by `build_backlog.py`. Edit the source, not this file.")
    w("Design: `VISION.md`, `ARCHITECTURE.md`, `NAV-CORE.md`, `UX.md`, decisions in `adr/`.")
    w("")
    w("## How to read it")
    w("")
    w("- **Priority:** " + "; ".join(f"{k} {v}" for k, v in PRIORITIES.items()) + ".")
    w("- **Effort:** " + "; ".join(f"{k} {v}" for k, v in EFFORTS.items())
      + ". For one developer who knows the stack. Estimates, not measured.")
    w("- **Done when:** the acceptance check. A story without a passing check is not done.")
    w("- A story never depends on a story planned in a later milestone (checked by the script).")
    w("")
    w("## Milestones")
    w("")
    w("| Milestone | Goal | Stories | P0 | S | M | L |")
    w("|---|---|---|---|---|---|---|")
    for ms, goal in MILESTONES.items():
        sub = [s for s in stories if s["ms"] == ms]
        eff = Counter(s["effort"] for s in sub)
        p0 = sum(1 for s in sub if s["prio"] == "P0")
        w(f"| {ms} | {goal} | {len(sub)} | {p0} | {eff['S']} | {eff['M']} | {eff['L']} |")
    eff = Counter(s["effort"] for s in stories)
    p0 = sum(1 for s in stories if s["prio"] == "P0")
    w(f"| Total | | {len(stories)} | {p0} | {eff['S']} | {eff['M']} | {eff['L']} |")
    w("")
    w("## Epics")
    w("")
    w("| Epic | Name | Stories | Milestones |")
    w("|---|---|---|---|")
    for code, (name, _) in epics.items():
        sub = [s for s in stories if s["id"].startswith(code + "-")]
        mss = sorted({s["ms"] for s in sub})
        w(f"| [{code}](#{code.lower()}-{re.sub(r'[^a-z0-9]+', '-', name.lower()).strip('-')}) | {name} "
          f"| {len(sub)} | {mss[0]} to {mss[-1]} |" if len(mss) > 1 else
          f"| [{code}](#{code.lower()}-{re.sub(r'[^a-z0-9]+', '-', name.lower()).strip('-')}) | {name} "
          f"| {len(sub)} | {mss[0]} |")
    w("")
    w("## Order of work, by milestone")
    w("")
    for ms, goal in MILESTONES.items():
        sub = [s for s in stories if s["ms"] == ms]
        w(f"### {ms}: {goal}")
        w("")
        for prio in PRIORITIES:
            ids = [s["id"] for s in sub if s["prio"] == prio]
            if ids:
                w(f"- **{prio}:** " + ", ".join(ids))
        w("")
    w("## Stories by epic")
    w("")
    for code, (name, desc) in epics.items():
        w(f"### {code}: {name}")
        w("")
        w(desc + ".")
        w("")
        w("| ID | M | P | E | Story | Depends on | Done when |")
        w("|---|---|---|---|---|---|---|")
        for s in stories:
            if s["id"].startswith(code + "-"):
                w(f"| {s['id']} | {s['ms']} | {s['prio']} | {s['effort']} | {cell(s['title'])} "
                  f"| {', '.join(s['deps']) or '-'} | {cell(s['done'])} |")
        w("")
    return "\n".join(out).rstrip() + "\n"


def main():
    epics, stories, errors = parse()
    errors += validate(epics, stories)
    if errors:
        print("\n".join(errors))
        return 1
    if "--check" not in sys.argv:
        OUT.write_text(render(epics, stories), encoding="utf-8")
    by_ms = Counter(s["ms"] for s in stories)
    print(f"{len(stories)} stories, {len(epics)} epics; " + ", ".join(f"{m} {by_ms[m]}" for m in MILESTONES))
    return 0


if __name__ == "__main__":
    sys.exit(main())
