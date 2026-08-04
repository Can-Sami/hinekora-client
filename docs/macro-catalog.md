# What V5 and Cobalt actually automate

Full feature inventory of both reference clients, read from source (not
guessed from filenames). Companion to [feature-survey.md](feature-survey.md),
which covers *techniques* worth porting; this one is the *catalog*.

- **V5** — 91 modules, a mature Hypixel SkyBlock grind suite (ChatTriggers JS).
- **Cobalt** — 17 entries, of which only 3 are macros; it is a *platform*
  (GUI, theming, HUD editor, addon API) that barely has content yet.

Legend: `soph N` = implementation depth, 1 (a few dozen lines of clicking) to
5 (state machine with pathing, failsafes, recovery).

## V5 — Farming (Garden), 23 modules

The most complete category. One shared **Farming Macro** engine (soph 5) does
crop-breaking, wall detection, loadout swaps, Sprayonator re-use, pest pauses,
and hands off to the rewarp routine. On top of it sit ~12 *layout* macros —
the differentiator is the farm shape:

| Layout | Pattern |
|---|---|
| S-Shape | horizontal boustrophedon: strafe row, tap forward, strafe back |
| Forward S-Shape Cocoa | walk forward/back down vertical two-wall lanes |
| AD Rotating Melon | 45° diagonal strafe, physically rotates view 90° at each wall |
| W/S rows | crop, flower, melon, mushroom, sugar cane — each with a tuned yaw preset |
| A/D rows | cactus, cocoa — bounce between row ends |
| Vertical Crop | strafe between the walls of a vertical megafarm column |
| SDS Staircase Mushroom | alternates plain strafe and diagonal strafe down steps |
| S-Shape Sugar Cane | S pattern aligned to a 45°-rotated plot |

Around the loop: **Rewarp Handler** (soph 5, teleport to barn → auto-sell →
visitors → Philip → pest killer → warp back to the exact block), **Pest Killer**
(soph 5, reads infested plots from tab, `/tptoplot`, and when no pest is visible
traces the angry-villager *particle trail* to extrapolate a direction),
**Visitor Macro**, **Auto Sell**, **Loadout Handler** (swaps gear sets per
phase), plus shared randomized-delay settings.

## V5 — Mining, 16 modules

- **Mining Bot** (soph 5) — the block engine: scan, raytrace a visible face,
  tick-glide the break prediction, strafe around awkward blocks, fire abilities.
- **Commission Macro** (soph 5) — the whole Dwarven grind: read commissions from
  tab, path to spots (skipping occupied ones), mine or kill, sell trash, refuel
  the drill, walk the emissary circuit.
- **Ore Macro** (soph 5) — record an etherwarp/walk route, replay forever, with
  etherwarp retry by cycling aim points.
- **Gemstone Macro**, **Tunnels Miner** (ships a 480 KB dump of every recorded
  vein coordinate), **Glacite Commission** (warps back to camp on Cold debuff),
  **Glowing Mushroom**, **Excavator** (plays the scrap minigame),
  **Powder Macro**, **Scatha Macro**, **Nuker**.
- Utilities: **Lobby Hopper** (rejoin until a low-day island),
  **Pingless Miner**, **Jasper Drill Exploit** (cancels the abort-destroy packet).

## V5 — Foraging & Skills, 17 modules

- **Auto Experiments** (soph 5) — plays Chronomatron/Ultrasequencer/Superpairs,
  memorizes sequences, buys XP bottles when it needs levels.
- **Stridersurfer** (soph 5) — fish, detect the spawn, kill combo, pet swap.
- **Mudworm** and **Lushlilac** etherwarp nukers (soph 4–5) — Galatea grinds
  that warp hub→island to reset spawns when mana runs out.
- **Route Walker** (soph 4) — record a route, walk/etherwarp it forever,
  optionally holding left-click: a generic grind loop.
- **Foraging Bot**, **Sea Lumie** (BFS through water), **Fishing Macro** (hype
  rotation with Hyperion casts), **Fishing Helper** (reel + recast + pet swap),
  **Chocolate Factory**, **Auto Harp**, **Minion Collector**, **Jerry Box**.
- Non-Hypixel: **FishOnMC** (a different server's fishing minigame, sells and
  walks back) and **Wynn Profession** (Wynncraft gathering with ~60 hardcoded
  blacksmiths for tool repair).

## V5 — Combat, QoL, Visuals, 35 modules

- **Combat Bot** (soph 5) — shared kill engine other macros plug into.
- Grind macros: **Pelt Macro** (Trevor hunts, parses location from chat),
  **Rat Macro** (hub rats, lobby hops when empty), **SunGecko** (Rift boss),
  **Beachballer** (simulates the ball's arc and walks under it), **Auto Combine**
  (anvil book fusion), **Auto Fusion Repeat**, **Auto Beg**.
- Anti-detection: **Scheduler** (randomized 10–240 min sessions, disconnects,
  10–180 min breaks, reconnects and restarts — persisted to disk),
  **Failsafes** config, **Discord Integration** (screenshot every 5 min).
- QoL: **Inventory Walk**, **Cancel Interact**, **Leftclick Etherwarp**,
  **Auto Conversation**, **Auction Helper**, **ChatQOL**, **Macro Controllers**
  (force third person, cap FPS, mute, skip world rendering while macroing),
  **Rat Protection** (token-theft mitigation via session-server rate limiting).
- Visuals: **Freecam**, **Freelook**, **HUD**, **GIF overlay**, **Music Overlay**,
  **Profile Hider**, **Block Visual** (etherwarp landing legality),
  **Structure ESP**, **Pest/Rat/Player/Glowing-Mushroom/HideonLeaf ESP**,
  **Mob Hider**.

## Cobalt — 17 entries, 3 macros

Content: **Fishing** (soph 3, effectively what hinekora's AutoFisher does),
**AutoHarp**, **AutoClicker** (CPS jitter + hit-result gating), **AutoSprint**.

Everything else is platform: **Config GUI** (Skia-rendered, animated),
**HUD Editor** (drag/snap/resize), **ThemeManager** (13-key JSON palettes, six
presets, live reload), **Modules/Scripts/Themes pages**, **AddonManager**
(third-party jars with their own mixins), **Rotations** engine, **NickHider**
(Font mixin), **PerformanceHUD**, **DiscordRPC**, `/cobalt` commands.

## Reading for hinekora

Three structural notes, not feature requests:

1. **The layout macros are one engine plus presets.** Twelve V5 "macros" are
   the same walk-until-stalled loop with different yaw/pitch constants and turn
   rules. A hinekora farming feature would be *one* feature with a layout
   setting, not twelve.
2. **The grind loop is the hard part, not the grind.** Every soph-5 module is
   mostly rewarp, restock, sell, recover, re-path. The mining/farming itself is
   the small half.
3. **Cobalt is where hinekora is headed, structurally** — its whole surface is
   GUI, theming, HUD, and an addon API. We already have the settings GUI; the
   HUD and per-feature status panel are the natural next platform pieces.
