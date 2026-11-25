# Recorder: gameplay as training data

The **Recorder** feature (QoL in the menu) records your own play for training
a policy: the raw keyboard and mouse, the state you decided from, and a small
video of the screen, all on the 20 Hz tick clock. It sends nothing and presses
nothing.

## Using it

1. `brew install ffmpeg` once (without it only the video is skipped).
2. Play. With **Auto record** on (the default) it starts by itself as soon as
   you are in a world and a red dot shows top-right.
3. Stop playing. After **Idle stop** minutes (3) without touching mouse or
   keyboard the recording ends, and a new one starts when you come back, so a
   day becomes one folder per sitting. Closing the game also finishes the files.

Switching the recorder off by hand (menu, or the "Toggle Recorder" key) keeps
it off until you switch it on again or restart the game. It also stays off
after a failure, and it will not start with under 5 GB free on the disk
(it stops at 2 GB).

Bind **Recorder: Mark This Moment** in Controls to drop a numbered `mark`
event whenever something is worth finding again (a good run, a mistake, a
player in the way). Nothing else needs labelling while you play: area, held
item, what was mined and when you paused are all read from the stream later,
see [Finding what you recorded](#finding-what-you-recorded).

Settings: auto record, idle stop, video on/off and size (360p default), block
cube radius (4), segment length (5 min), REC dot. Entities are saved within
24 blocks; that is fixed (`sampling.entityRadius` in older sessions says what
they used).

Keep the window size, FOV, GUI scale and resource pack the same across
sessions. The model sees pixels, so every one of those changes what it sees.
All of them are written to `meta.json` so sessions can be filtered later.

## On disk

`~/hinekora-data/recordings/<yyyyMMdd-HHmmss-SSS>/`, outside the game profile
so a modpack reinstall cannot take it along. Start the game with
`-Dhinekora.data=/some/where` to put `recordings/` elsewhere. Sessions from
schema 1 are under `<game dir>/hinekora/recordings/`.

| File | What |
|---|---|
| `meta.json` | schema version (2; what changed is at the end), window and framebuffer size, options (FOV, sensitivity, GUI scale, packs), key bindings, video size, sampling settings; on stop also counts: ticks, `videoFramesPerSegment`, duplicates, skipped ticks, dropped lines, and `videoStoppedAtTick` if the video failed |
| `ticks-NNNN.jsonl.gz` | one JSON object per tick, gzip, sync-flushed every second |
| `video-NNNN.mp4` | H.264, 20 fps, fragmented MP4 (plays even after a crash) |
| `video-NNNN.log` | ffmpeg's stderr for that segment, usually empty |

Segment `NNNN` of the ticks and of the video cover the same ticks.

**Alignment:** a tick's `vf` is the index of its frame inside the same
segment's video, or `-1` when no frame was taken that tick (the encoder was
behind, or the video has stopped). Frames are never skipped inside a file: a
frame that was promised and failed is written as a copy of the previous one
(`videoDuplicates` in meta). The frame is the last one rendered before the tick
ended, so it shows what you were looking at when the tick's input happened.

Treat a `vf` at or past `videoFramesPerSegment[segment]` as missing. That
happens only for the last few ticks before the game closed (their GPU copies
never landed) or right before a `video_stopped` event.

## Tick record

Every tick has the fast fields; anything absent is empty or false.

| Key | Meaning |
|---|---|
| `t` | tick number since the session started |
| `ms` | wall clock, epoch ms |
| `vf` | video frame index in this segment, `-1` if none |
| `rf` | HUD passes rendered so far; equal `rf` on consecutive ticks means the frame did not change (FPS under 20). Frozen while the HUD is hidden (F1) |
| `in` | the player's physical input this tick, see below |
| `p`, `v` | position and velocity, blocks and blocks/tick |
| `r` | `[yaw, pitch]` in degrees |
| `og`, `spr`, `snk` | on ground, sprinting, sneaking |
| `slot` | selected hotbar slot |
| `hc`, `vc`, `wet`, `use` | present (true) while: walking into something, hitting floor or ceiling, in water, using an item |
| `hurt` | ticks left of the hurt flash, absent when 0 |
| `km` | game key mappings down: `fwd back left right jump sneak sprint attack use`. Includes keys a macro holds, unlike `in` |
| `look` | crosshair target: block `{b:[x,y,z], id, f:face, d:distance}` or entity `{e:id, t:type, n:name}` |
| `dig` | block being broken `{b, p:progress 0..1}` |
| `cur` | GUI cursor `[x, y]` in GUI-scaled pixels while a screen is open |
| `auto` | Hinekora features that automate and were on. **Absent means every input that tick was human**; filter training data on it |
| `ev` | events since the previous tick, see below |

### `in`: physical input

From GLFW callbacks, so it is only what your hands did. Only recorded while
in a world. **Keys are not recorded while a typing screen is open** (chat,
commands, signs, book, anvil, pause menu; anything that is not an inventory
or chest screen), so typed text such as commands and passwords never reaches
disk. Mouse buttons still are.

| Key | Meaning |
|---|---|
| `kh` | keys held at the end of the tick (GLFW key codes) |
| `kd`, `ku` | keys pressed / released during the tick. A tap shorter than a tick is in both and not in `kh` |
| `mh`, `md`, `mu` | the same for mouse buttons (0 left, 1 right, 2 middle) |
| `d` | mouse movement `[dx, dy]` in screen pixels, summed over the tick. Camera turn in degrees is the change in `r` |
| `s` | scroll `[x, y]` summed |
| `raw` | every press/release `[micros into the tick, "k" or "m", code, action]` (action 1 press, 0 release) |

A key or button already down when the recording starts is in `kh`/`mh` from
the first tick with no press edge.

`meta.json` `keys` maps each binding (`key.forward`, `key.attack`, ...) to its key, so codes can be turned into actions.

## Events (`ev`)

Each is `{"k": kind, ...}`. Change-only kinds carry `v` and are emitted only
when the value changed; carry the last one forward to know the current value.
All of them are re-emitted after a world change (`world`).

| Kind | When | Payload |
|---|---|---|
| `world` | joined a new world (warp, lobby swap) | none |
| `gap` | over a second passed since the last tick (loading, away); input from the gap is dropped | `ms` |
| `fb` | framebuffer size at start and on every resize; the video keeps its size and stretches | `v`: `[w, h]` |
| `video_stopped` | the video failed; every later tick has `vf: -1` | `why` |
| `held` | main-hand item changed | `v`: item |
| `hotbar` | checked every 5 ticks | `v`: 9 items |
| `inv` | every 10 ticks | `v`: 36 items (0-8 hotbar) |
| `hp` | changed | `v`: `[health, max]` |
| `screen` | screen opened/closed | `v`: `{cls, title}` or null |
| `cont` | every 5 ticks while a container is open | `v`: its non-empty slots, items with `i` (slot) and `lore` (8 lines max) |
| `wp` | TunnelsGuide target changed | `v`: `{kind, name, spot:[x,y,z], next:[x,y,z], len}` or null. `next` is the next point of the drawn path |
| `comm` | every 10 ticks | `v`: `[[name, progress 0..1], ...]` from the tab list |
| `area` | every 20 ticks | `v`: tab list "Area:" |
| `tab` | every 20 ticks | `v`: all tab lines (powders, pickaxe ability, cold...) |
| `sb` | every 10 ticks | `v`: sidebar, title first |
| `ents` | every tick | `v`: the nearest 64 entities in range, see below |
| `vox` | every 20 ticks | block cube, see below (not change-only) |
| `chat` | a chat line | `txt` |
| `ab` | action bar changed | `txt` |
| `title`, `sub` | title / subtitle shown | `txt` |
| `click` | container slot click | `c` container id, `s` slot, `b` button, `a` click type, `item` |
| `blk` | server changed a block, anywhere loaded | `b`, `id`, and `st` (`"[half=top,...]"`) when the block has properties |
| `chunk` | a chunk as the client has it, see below | `x`, `z`, `s` |
| `brk` | server showed a crack stage on a block | `e` whose (entity id), `b`, `s` stage 0-9, anything else clears it |
| `snd` | server played a sound | `id`, `vol`, `pitch`, and `p` (position) or `e` (entity id) |
| `par` | server spawned particles, first 32 a tick | `id`, `p`, `n` count when over 1 |
| `par_more` | particles past the 32 that tick | `n` |
| `kb` | server set your velocity (hit, launch) | `v` |
| `tp` | server set your position (warp, lag-back, check) | `p`, `yaw`, `pitch`, `from` (where you stood) |
| `mark` | you pressed the mark key | `n`, counting from 1 |

An item is `{sb: SkyBlock id, name, n: count}`, or `{id: minecraft id, ...}`
for a plain item, or null for an empty slot.

### `ents`

`{e: id, t: type, n: name, p: [x,y,z], bb: [width, height]}` to 0.01 blocks,
nearest first (`bb` from 25 Nov 2026; sessions before it have none), plus
when they apply: `r` `[head yaw, pitch]` in whole degrees (living entities),
`hp` health (not armor stands), `eq` `{h: helmet, m: main hand}` as SkyBlock
ids or minecraft ids, `iv` invisible, `pl` a real player (not an NPC).
Velocity is the change in `p` between ticks. Whether you could see one is
not stored: work it out from the world below and your `p`, `r` and FOV.

### `chunk`: the world

Every chunk the client has loaded is written once, nearest first, four a
tick, starting when the recording does and again after each `world`; chunks
the server sends later follow as they arrive. Carry them forward and apply
`blk` on top and you have every block at every tick, which is what makes
line of sight, "when did that vein come into view" and any block grid a
later decision instead of a recording setting.

`s` lists the sections that are not all air: `y` is the section's index
(blocks `y*16` to `y*16+15`), `pal` its palette with properties spelled out
(`minecraft:oak_stairs[facing=north,half=bottom,...]`). A one-entry palette
means the whole section is that block; otherwise `w` and `idx` are as in
`vox` below, 4096 indices, x fastest, then z, then y:

```python
def section(sec):  # -> [y][z][x] array of palette strings
    pal = np.array(sec["pal"])
    if "idx" not in sec:
        return np.full((16, 16, 16), pal[0])
    raw = np.frombuffer(base64.b64decode(sec["idx"]), dtype=np.uint8 if sec["w"] == 1 else ">u2")
    return pal[raw.reshape(16, 16, 16)]
# block (X, Y, Z) is section(sec)[Y - sec["y"] * 16][Z - ev["z"] * 16][X - ev["x"] * 16]
```

### `vox`

`o` is the cube's min corner, `n` its side, `pal` the block ids, `w` bytes per
index (1 or 2, big-endian), `idx` base64 indices with x fastest, then z, then y:

```python
import base64, numpy as np
raw = np.frombuffer(base64.b64decode(ev["idx"]), dtype=np.uint8 if ev["w"] == 1 else ">u2")
cube = raw.reshape(ev["n"], ev["n"], ev["n"])  # [y][z][x]
ids = np.array(ev["pal"])[cube]
```

## Reading a session

```python
import gzip, json, pathlib
import av  # pip install av

session = pathlib.Path(".../hinekora/recordings/20261114-201500")
for seg in sorted(session.glob("ticks-*.jsonl.gz")):
    n = seg.name[6:10]
    ticks = [json.loads(line) for line in gzip.open(seg, "rt")]
    frames = [f.to_ndarray(format="rgb24") for f in av.open(str(session / f"video-{n}.mp4")).decode(video=0)]
    for tick in ticks:
        if "auto" in tick or not 0 <= tick["vf"] < len(frames):
            continue  # not human, or no frame
        frame = frames[tick["vf"]]
```

A segment cut off by a crash ends in a truncated gzip block. Python's `gzip`
raises `EOFError` at the end; every line before it is intact, so read line by
line and stop there.

## Finding what you recorded

```
python3 tools/recorder_sessions.py            # every session under ~/hinekora-data/recordings
python3 tools/recorder_sessions.py --json     # the same for a script
```

One block per session: minutes of active human play (macro ticks and pauses
over 5 s left out), where (tab area and sidebar zone), what was held, what
was mined, and the marks. It is all derived from the stream, so a better
rule later relabels every old session too.

## Schema 2 (19 Nov 2026)

Added: `chunk`, `brk`, `snd`, `par`, `par_more`, `kb`, `mark` events; `hc`,
`vc`, `wet`, `use`, `hurt` on the tick; `st` on `blk`; `from` on `tp`; `r`,
`hp`, `eq`, `iv`, `pl` on entities. Changed: `ents` every tick instead of
every 10, positions to 0.01 instead of 0.1, 64 instead of 48; `blk` no
longer limited to 12 blocks; held keys seeded at the start.

## Things that show in the video

- The REC dot (top-right, 4 GUI pixels). Turn it off in settings, or mask it.
- TunnelsGuide's path and box, and any other overlay that is on. That is what
  you saw and acted on, so it belongs in the data, but a model trained with it
  will expect it.

Chat lines are recorded as shown, other players' messages included, and so are
nearby players' names (`ents`) and the tab list. The files stay on this machine;
think before sharing a session.
