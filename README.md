# MCP Bridge for Minecraft 26.3 (version 1.2.0)

A Fabric mod that lets an AI (Claude, Codex, …) see and control a Minecraft world over MCP.
It is based on [MCP Bridge: AI Control](https://www.curseforge.com/minecraft/mc-mods/mcp-bridge-ai-control) 1.0.0 by Lilyan (MIT). The mod was decompiled, ported to 26.3 and extended.

## Download

Get the jar from [Releases](../../releases) and put it into the `mods` folder together with Fabric API.

## Building

```powershell
.\build.ps1    # -> build\minecraftmcp-1.2.0.jar
.\check.ps1    # checks that every Minecraft call exists in 26.3
```

Requires `build-tools\jdk-25.*` (Temurin JDK 25) and an UltimMC install with 26.3 (paths: see the parameters in `build.ps1`).

Without a Minecraft install: `python tools/ci_build.py` downloads Minecraft, Fabric Loader and Fabric API itself (only JDK 25 is needed). GitHub Actions does the same on every push. A tag like `v1.2.0` also creates a release with the jar; the tag version must match `fabric.mod.json`:

```
git tag v1.2.0
git push origin v1.2.0
```

## New since 1.0.0

| Tool | What it does |
|---|---|
| `undo`, `undo_history` | Reverts the last up to 20 edits made with `set_block`, `fill_blocks`, `place_blocks`, `place_structure` and `set_inventory_slot` (containers). Kept in memory, up to 200,000 blocks; a restart clears the history. Entities placed by `place_structure` with `include_entities` are removed by `undo` as well. |
| `get_block` | Now returns the full block state (e.g. `facing`, `half`) and the block entity type. |
| `get_heightmap` | Surface height and top block for up to 64 × 64 columns. |
| `read_region` | Reads a box of up to 8192 blocks layer by layer, with a palette of block states. |
| *(automatic)* | Unloaded chunks are loaded temporarily for every tool and released afterwards. |
| `save_structure`, `place_structure`, `list_structures` | Save and place vanilla structure files (`.nbt`), optionally rotated or mirrored. Saved under `<world>/generated/<namespace>/structures/`. |
| `list_structures` with `namespace`, `search`, `limit` | Filters the list (mods often ship thousands of structures). When the list is cut off, the count per namespace is included. |
| `run_command` with `load_x1`/`load_z1`/`load_x2`/`load_z2` | Loads the area while the command runs, so `clone`, `fill`, `setblock` and `place template` work far from players without a manual `forceload`. |
| `get_container`, `set_inventory_slot` | Read the contents of chests and other containers; set single slots in containers or player inventories. |
| `list_registry` | What exists in the game, including mods: blocks (with their state values such as `facing`), items, entities, any other registry (e.g. `enchantment`, `worldgen/biome`), installed mods (`mods`) and commands with syntax (`commands`). Filters: `namespace` (mod ID) and `search` (words in the ID or English name); page with `offset`. |
| *(automatic)* | On connect, the mod tells the AI about every mod that adds blocks, items or entities, with its description. The AI is asked to prefer their blocks when they fit the task (e.g. a road mod when building a road). `get_server_status` also lists the namespaces as `content_mod_namespaces`. |
| `get_events` | Event log since a cursor: `join`, `leave`, `chat`, `death` (players and named mobs), `block_break` (by players), `dimension_change`. Pass the returned `next` as `since` on the next call. The last 1000 events are kept in memory; `missed` shows that older events have already dropped out. Filter: `types` (e.g. `chat,death`). |

### HTTPS

Enable HTTPS in `config/mcpbridge.json`:

```json
"https": true,
"tlsNames": ["203.0.113.10"]
```

- **Certificate:** On start the mod creates a self-signed certificate with `keytool` from the Java runtime (EC P-256, valid for 10 years). It covers `localhost`, `127.0.0.1`, the `bind` address and every entry in `tlsNames`.
- **Files:** The private key is in `config/mcpbridge/keystore.p12`. The public certificate for clients is `config/mcpbridge/mcpbridge-cert.pem`.
- **Regeneration:** If `tlsNames` or `bind` change, the certificate is created again. Clients then need the new PEM file.
- **Clients:** They must trust the PEM file. For Node-based clients (Claude Code, `mcp-remote` for Claude Desktop, Cursor, …) set `NODE_EXTRA_CA_CERTS=<path to the PEM file>`. `connect-ai.ps1` sets this up automatically.
- **Self-test without Minecraft:** `tools/TlsSelfTest.java` checks creation, names, handshake and regeneration.

Small changes:
- `nearby_entities` now searches a sphere instead of a cube.
- `set_gamemode` also answers when the mode does not change.
- All tool descriptions and messages are in English.
- The version note "26.2" was removed from the instructions.
- Coordinates with decimals are floored correctly (before, −1767.4 ended up at −1767 instead of −1768).

## Test list

Run all tests in a creative singleplayer world on open ground:

1. `get_block` on a door → `properties` contains `facing`, `half` and `hinge`.
2. `fill_blocks` with 5 × 5 × 5 stone → message "125 blocks changed, undo available". Then `undo_history` and `undo` → the stone is gone and the terrain is as before.
3. `place_blocks` with a door (both halves) and a bed → `undo` restores the previous state without leftover half doors.
4. Place a chest, `set_inventory_slot` (slot 0, `minecraft:diamond`, 5) → `get_container` shows the 5 diamonds. `undo` → the chest is empty again and no diamonds lie on the ground.
5. `set_inventory_slot` with `player` (slot 40, `minecraft:shield`) → the shield is in the offhand.
6. `get_heightmap` for 16 × 16 → heights and top blocks match the terrain.
7. `read_region` for a small building → palette and layers are correct.
8. `save_structure` for a building, then `list_structures` → the name appears. `place_structure` next to it with `rotation` 90 → rotated copy; `undo` removes it again.
9. `get_block` / `fill_blocks` 2000 blocks away (unloaded chunk) → works. `run_command` `forceload query` afterwards shows no leftover chunk.
10. `nearby_entities` with radius 5 → nothing further than 5 blocks away.
11. `set_gamemode` to the current mode → message "already in … mode".
12. HTTPS: set `"https": true` in `mcpbridge.json` and start Minecraft → the log shows `MCP ready: https://…` and `mcpbridge-cert.pem` exists. Then run `connect-ai.ps1 -Ai claude-code -GameDir …` → message "Minecraft responds". Restart Claude Code and call a tool.
13. Plain HTTP request to the HTTPS port (`curl http://127.0.0.1:25876/mcp`) → fails. There is no fallback to unencrypted HTTP.
14. Events: write in chat, break a block, go to the Nether and die. Then `get_events` → `chat`, `block_break`, `dimension_change` and `death` with positions. A second call with `since` = `next` returns an empty list. `types: "chat"` returns only chat. Self-test without Minecraft: `tools/EventsSelfTest.java`.
15. `list_registry` with `block` and `search: "oak stairs"` → `minecraft:oak_stairs` with `properties` (`facing`, `half`, `shape`, `waterlogged`). `mods` → installed content mods with block/item counts. `commands` with `search: "forceload"` → syntax lines.
16. With a content mod installed (e.g. a road mod): reconnect Claude and just say "build a road" → Claude names the mod on its own and builds with its blocks.
17. `list_structures` with `namespace: "mcp"` → only your own structures; without a filter and with `limit: 5` → `total` and `namespaces`.
18. Save a structure with an armor stand (`include_entities: true`), place it with `include_entities: true`, then `undo` → blocks and armor stand are gone and no items lie around.
19. Far away from all players: `run_command` `setblock X Y Z minecraft:gold_block` without a load area → "not loaded"; with `load_x1..load_z2` around the spot → works. `forceload query` afterwards shows nothing left over.
