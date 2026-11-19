#!/usr/bin/env python3
"""What is in the recordings: one line per session, or one session in detail.

    recorder_sessions.py                 every session under ~/hinekora-data/recordings
    recorder_sessions.py DIR [DIR...]    these session folders, or folders of sessions
    recorder_sessions.py --json ...      the same as JSON, for a labelling script

Nothing here is stored in the recordings; it is all worked out from the tick
stream, so a better rule later relabels every old session too. Standard
library only. Format: docs/recorder.md.
"""
import collections
import gzip
import json
import pathlib
import sys

TICKS_PER_SECOND = 20
IDLE_TICKS = 5 * TICKS_PER_SECOND  # this long without touching anything is a pause
# The sidebar line naming the zone inside an island starts with one of these:
# vanilla font, the Rift, and the glyph the SkyBlock resource pack swaps in.
ZONE_MARKS = ("⏣", "ф", "\ue067")


def ticks(session):
    """Every tick record in order. A segment cut off by a crash ends mid-block; keep what came before."""
    for segment in sorted(session.glob("ticks-*.jsonl.gz")):
        try:
            with gzip.open(segment, "rt", encoding="utf-8") as lines:
                for line in lines:
                    yield json.loads(line)
        except (EOFError, json.JSONDecodeError, gzip.BadGzipFile):
            continue


def item_name(item):
    return (item.get("sb") or item.get("id") or "?") if item else "empty hand"


def summarize(session):
    meta = json.loads((session / "meta.json").read_text()) if (session / "meta.json").exists() else {}
    area, zone, held = "?", "", "empty hand"
    total = human = active = quiet = chunks = 0
    by_area, by_held, mined = collections.Counter(), collections.Counter(), collections.Counter()
    marks, digging = [], None
    for tick in ticks(session):
        total += 1
        mined_now = []
        for event in tick.get("ev", ()):
            kind = event["k"]
            if kind == "area":
                area = event["v"] or "?"
            elif kind == "sb":
                zone = next((line[1:].strip() for line in event["v"] or () if line[:1] in ZONE_MARKS), "")
            elif kind == "held":
                held = item_name(event["v"])
            elif kind == "mark":
                marks.append(tick["t"])
            elif kind == "chunk":
                chunks += 1
            elif kind == "blk" and digging and event["b"] == digging[0] and event["id"] != digging[1]:
                mined_now.append(digging[1])
        look, dig = tick.get("look", {}), tick.get("dig")
        if dig:  # the block under the crosshair while digging it is the one being dug
            if look.get("b") == dig["b"]:
                digging = (dig["b"], look["id"])
        quiet = 0 if "in" in tick else quiet + 1
        if "auto" in tick:
            continue  # a macro was on: not the player's own play
        human += 1
        if quiet < IDLE_TICKS:
            active += 1
            by_area[f"{area} / {zone}" if zone else area] += 1
            by_held[held] += 1
            mined.update(mined_now)
    return {
        "session": session.name,
        "path": str(session),
        "schema": meta.get("schema"),
        "minutes": round(total / TICKS_PER_SECOND / 60, 1),
        "human_minutes": round(human / TICKS_PER_SECOND / 60, 1),
        "active_minutes": round(active / TICKS_PER_SECOND / 60, 1),
        "video": bool(meta.get("video", {}).get("enabled")),
        "world_chunks": chunks,
        "areas": {name: round(n / TICKS_PER_SECOND / 60, 1) for name, n in by_area.most_common()},
        "held": {name: round(n / TICKS_PER_SECOND / 60, 1) for name, n in by_held.most_common(5)},
        "mined": dict(mined.most_common(8)),
        "marks": marks,
    }


def sessions(roots):
    for root in roots:
        root = pathlib.Path(root).expanduser()
        if (root / "meta.json").exists() or any(root.glob("ticks-*.jsonl.gz")):
            yield root
        elif root.is_dir():
            yield from sorted(child for child in root.iterdir() if child.is_dir())


def main(argv):
    as_json = "--json" in argv
    roots = [arg for arg in argv if not arg.startswith("--")] or ["~/hinekora-data/recordings"]
    summaries = [summarize(session) for session in sessions(roots)]
    if as_json:
        json.dump(summaries, sys.stdout, indent=1, ensure_ascii=False)
        print()
        return
    for s in summaries:
        top = lambda counts: ", ".join(f"{name} {value}" for name, value in list(counts.items())[:3]) or "-"
        print(f"{s['session']}  {s['active_minutes']:>6} min active of {s['minutes']:>6}"
              f"  schema {s['schema']}  marks {len(s['marks'])}")
        print(f"    areas: {top(s['areas'])}")
        print(f"    held:  {top(s['held'])}")
        print(f"    mined: {top(s['mined'])}")
    total = sum(s["active_minutes"] for s in summaries)
    print(f"{len(summaries)} sessions, {total / 60:.1f} h of active human play")


if __name__ == "__main__":
    main(sys.argv[1:])
