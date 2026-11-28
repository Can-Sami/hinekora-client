# Agent: the trained policy playing

The **Agent** feature (QoL in the menu) hands the keyboard and mouse to a
policy trained in [hinekora-agent](https://github.com/Can-Sami/hinekora-agent).
The policy runs outside the game, in `hka serve`, on the same machine.

Only for a world you own. On a public server this is a bot and against the
rules there.

## Using it

1. In hinekora-agent: `uv run hka serve --run ~/hinekora-data/runs/<run>`.
   It prints `waiting on 127.0.0.1:25599`.
2. In the menu say what to go for under Agent. **Mine**: Tungsten, Gemstone,
   Umber, Glacite, or **Blocks** for whatever is picked under the Blocks
   setting (logs, another ore), or Nothing. **Kill**: kinds of mob as the game
   types them (zombie, wolf); a mob nearby comes before a block. **Tool slot**
   and **Weapon slot**: where the tool and the weapon are on the hotbar, 0 to
   have the first drill, pickaxe or axe, and the first sword, found. All of it
   is sent when the agent is switched on.
3. In a world, switch **Agent** on (menu, or bind "Toggle Agent").
4. Switch it off the same way. It also stops by itself on a world change, when
   the policy stops answering, and when the recorder stops.

For the first second it presses nothing while the chunks reach the policy.
Opening any screen (chat, inventory) releases every key until it is closed.

Sprint and sneak may be set to Toggle or Hold in the game's controls; the
agent brings the key to the state it wants either way. The policy always asks
for sprint, so with Toggle it presses the key once. A key that was down before
the agent wanted it (sprint toggled on by hand) is left as it was when it stops.

## What happens each tick

1. Switching on starts a new recording, so its first lines carry the loaded
   chunks and every change-only value, and the policy needs nothing from before.
2. At the end of a tick the recorder writes its line; the same line goes down
   the socket (`RecorderHooks.tap`).
3. The reply, one line, is applied at once, before the next tick reads input:

   ```
   {"keys": ["fwd", "attack"], "slot": 0, "yaw": -1.8, "pitch": 0.4, "goal": [2, 12.5, 118.5, -39.5]}
   ```

   `keys` are the `km` names and are held until a reply leaves them out (the
   tick `attack` goes down with a mob under the crosshair also counts as a
   click, since the game hits a mob on a click and mines on a hold); `yaw`
   and `pitch` are the degrees to turn during the next tick; `slot` may be
   missing (leave it). `goal` is only shown: the command (1 go, 2 break,
   3 teleport, 4 attack, 5 use an item) and where.

The first line the mod sends says what to go for (`Hello`):

```
{"hello": 1, "entityRadius": 24.0, "kinds": ["minecraft:mangrove_log"], "mobs": ["zombie"], "tool": 0, "weapon": 2}
```

`kinds` are names `hka serve` knows (`gemstone`) or block ids, and may be
empty; `mobs` are kinds of entity as the recorder's `t` names them; `tool` and
`weapon` are hotbar slots counted from 0 and are left out when the setting is
0. The policy is told the slot with each command, so it need not know the item.

The turn is spread over the frames until the next tick (`Turn`), a share each
frame, and whatever is left is turned as that tick starts. So the screen turns
smoothly and the tick still sees the whole turn, as it does with a mouse.

That is the alignment the policy was trained on: the state after tick *i*, the
input of tick *i+1*. A reply that takes over 100 ms, or is not an action, stops
the agent rather than letting ticks and replies slip apart.

Ticks played by the agent are recorded with `auto: ["Agent"]`, so training
skips them and a later correction round can find them.

## Limits

- The socket is loopback only: tick lines hold chat and other players' names.
- The server still sees one rotation a tick, as from any client; spreading the
  turn changes what is on screen, nothing else.
