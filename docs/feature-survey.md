# Feature survey: V5 and Cobalt

What's worth porting into hinekora, from a six-reader sweep of
[V5-Client/V5](https://github.com/V5-Client/V5) (ChatTriggers JS) and
[CobaltScripts/Cobalt](https://github.com/CobaltScripts/Cobalt) (Kotlin Fabric).
Ranked by value-per-effort for a deliberately small client. Source pointers are
files in those repos.

## Do-first — implemented 2026-08

1. **Anti-AFK gaze drift** (Cobalt `script/fishing/state/CatchState.kt`) —
   every 10–15 s (randomized), rotate to the first-cast aim point ± 0.25 jitter.
   A statue-still fisher is the loudest bot tell.
2. **World-change kill switch** (Cobalt `mixin/client/MinecraftMixin.java`) —
   Hypixel moves you lobby/island/limbo over one connection; a disconnect hook
   never fires. Watch `mc.level` identity per tick and force-disable features.
3. **Failsafe watchdog + staff-check signals** (V5 `failsafes/`) — randomized
   human reaction delay, revalidation at fire time, grace windows after world
   change/death. Signals: server-forced camera rotation, teleport check, forced
   hotbar slot change (`ClientboundSetHeldSlotPacket` vs current slot), velocity
   shove (filtered by `hurtTime`), and a real-player-nearby scan using the
   UUID-version trick (Hypixel NPCs are v2, real players v4).
4. **AFK-proof alert** (V5 `failsafes/AlertUtils.js`) — siren via `javax.sound`
   (ignores game volume) + `glfwRequestWindowAttention`. Skipped for now: the
   Discord webhook + screenshot variant (`utils/Webhooks.js`).
5. **Millisecond clocks** (Cobalt `util/scheduling/Clock.kt`) — draw delays in
   continuous ms instead of tick counts so timing distributions stay rich.

## Miner upgrades (next batch candidates)

- **Visible aim-point sampling** (V5 `MiningBot.js findVisibleAimPoint`,
  `utils/Raytrace.js`) — raytrace sample points on the ray-entry face instead of
  block centers; kills most sidestep dances and the aims-at-exact-center tell.
- **Clamped-AABB reach check** (V5 `NukerUtils.js isBlockInRange`) — distance to
  the nearest point of the block, matching server semantics; our center-distance
  check over-estimates by up to ~0.87 blocks. One line.
- **Cost-based target scoring** (V5 `MiningBot.js calculateBlockCost`) —
  `cost = base + dist*2 − lookDot*50`: picks the least-camera-movement block,
  plus a per-ore priority table. Replaces nearest-first.
- **Auto-jump on stuck** (V5 `utils/player/Movement.js`) —
  `horizontalCollision` + tiny motion + 500 ms cooldown → tap jump. Fixes the
  known "no jump over 1-block obstacles" ceiling in StrafeWalker.
- **Rotation polish** (V5 `OreRotations.js`, `PathWalker/PathRotations.js`) —
  GCD remainder carry (we discard sub-GCD error), warmup ramp scaled to flick
  size, PD spring-damper stepped per-frame for accelerate/coast/settle motion.
- **Visibility-stability penalty** (V5 `MiningBot.js`) — re-test aim visibility
  from 4 jittered eye positions; deprioritize sliver-visible blocks.

## Worth planning (moderate effort)

- **Session scheduler** (V5 `MacroScheduler.js`) — randomized run/break cycles
  with real disconnects and staged resume; unbroken multi-hour sessions are the
  classic ban heuristic.
- **Mouse-lock + ungrab** (Cobalt `MouseHandlerMixin`) — cancel `turnPlayer`
  during scripted rotations (hand-bump = spike tell); ungrab mode frees the OS
  cursor during AFK sessions.
- **TPS/ping monitor** (both repos, independently) — time
  `ClientboundSetTimePacket` gaps → trimmed-mean TPS; scale reaction windows and
  mine timings by `20/TPS`.
- **Status HUD** (V5 `visuals/HUD.js`) — per-feature `{label: () -> value}`
  lambdas, fixed-width value slots so the panel never resizes.
- **Freelook** (V5 `Freelook.js`) — camera decoupled from entity rotation via
  two small mixins; only the render camera moves.
- **Gizmos debug rendering** (Cobalt `GizmoRenderer.kt`) — vanilla 26.x
  `net.minecraft.gizmos.Gizmos` API; target-box/aim-point overlay in ~40 lines.
- **Tick-glide + pingless mining** (V5 `MiningBot.js`, `PinglessMining.js`) —
  predict break completion from a hardness table and pre-rotate; locally set
  broken blocks to air to skip one ping of dead time per block.
- **Intensity accumulator** (V5 `FailsafeUtils.js`) — leaky-bucket pressure from
  weak signals so combinations escalate; port the idea, not their sloppy decay.

## Parked

- Scoreboard/tablist context gating (Cobalt `util/server/`) — Hypixel encodes
  zone in the sidebar via team prefix/suffix; gate features on context.
- Inventory/lore helpers + auto-tool (V5 `MiningUtils.js ToolFinder`, Cobalt
  `InventoryUtils.kt`) — SkyBlock items identify by name/lore, not ID.
- Synthetic clicks through `MouseHandler.onButton` invoker (Cobalt `Mouse.kt`)
  — byte-identical to human clicks; adopt if `gameMode.useItem` ever looks off.
- InventoryWalk, mutual feature exclusion, recorded-route walking + pure-pursuit
  follower (V5 pathfinder) — when routes become a need.
- Event bus / class-per-state scripts (Cobalt) — over-engineering at our size.
- Mousemat sign-GUI rotations (V5) — farming-only; server-side rotation snap.

## Myth busted

Cobalt does **not** inject synthetic mouse deltas for rotations — it sets
`yRot/xRot` GCD-normalized like we already do. We are not behind there.
