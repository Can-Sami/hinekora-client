# Hinekora — AutoFisher design

Approved 2026-08-01.

## Scope

Client-side-only Fabric mod for Minecraft 26.1.2. First feature: an auto-caster
for Hypixel SkyBlock fishing. More features will be added later, so the mod has
a minimal feature framework from day one.

## Stack

- Minecraft 26.1.2, Fabric Loader 0.19.3, Fabric API 0.155.2+26.1.2
- Loom 1.17-SNAPSHOT, Gradle 9.5.1, Java 25, Mojang mappings (no Yarn for 26.x)
- Scaffolded from the official fabric-example-mod `26.1.2` branch
- `"environment": "client"` in fabric.mod.json — servers never load it

## Architecture

- `HinekoraClient` (entrypoint) — owns the feature list, registers keybinds,
  dispatches `ClientTickEvents.END_CLIENT_TICK` to enabled features.
- `feature/Feature` — abstract base: name, toggle keybind, enabled flag,
  per-tick hook, action-bar toggle feedback. New features subclass this and get
  added to `HinekoraClient.FEATURES`.
- `feature/fishing/AutoFisher` — the first feature.

No mixins; everything goes through Fabric API events.

## AutoFisher behavior

Bite detection is the SkyHanni method: on a bite, Hypixel spawns an armor stand
named `!!!` above the bobber. Each tick, if the player's `FishingHook` exists,
scan armor stands within 3.5 blocks of the hook for that name.

The player makes the first cast themselves — the mod idles after being toggled
on until a hook exists, then takes over the cycle. Toggling off re-arms that.

State machine (per tick, only when toggled on, holding a fishing rod, no screen
open):

- `WAITING`, no hook, not started → idle, wait for the player's own cast
- `WAITING`, no hook, started → right-click to recast, cooldown 6–12 ticks
- `WAITING`, hook + `!!!` marker → `BITTEN`, cooldown 1 tick (1 in 10: 2–4)
- `WAITING`, hook attached to an entity (`getHookedIn()`) or 40s with no bite →
  right-click to reel in and retry, cooldown 7–12 ticks
- `BITTEN` → right-click to reel in, back to `WAITING`, cooldown 7–12 ticks

Right-click = `gameMode.useItem()` + arm swing — the identical action a real
click produces. The mod sends no custom packets and reads only entity state the
server already sent.

Control: keybind (default `O`, rebindable in vanilla controls) toggles the
feature; action-bar message confirms ON/OFF.

## Out of scope (add when asked)

Config file/screen, sea-creature handling, multiple detection backends, HUD
overlay list of active features.
