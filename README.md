# MCP Bridge für Minecraft 26.3 (Version 1.2.0)

Fabric-Mod, über den eine KI (Claude, Codex, …) per MCP eine Minecraft-Welt sehen und steuern kann.
Basis ist [MCP Bridge: AI Control](https://www.curseforge.com/minecraft/mc-mods/mcp-bridge-ai-control) 1.0.0 von Lilyan (MIT). Der Mod wurde dekompiliert, auf 26.3 portiert und erweitert.

## Bauen

```powershell
.\build.ps1    # -> build\minecraftmcp-1.2.0.jar
.\check.ps1    # prüft, dass alle Minecraft-Aufrufe in 26.3 existieren
```

Benötigt `build-tools\jdk-25.*` (Temurin JDK 25) und eine UltimMC-Installation mit 26.3 (Pfade siehe Parameter in `build.ps1`).

Ohne Minecraft-Installation: `python tools/ci_build.py` lädt Minecraft, Fabric Loader und Fabric API selbst herunter (braucht nur JDK 25). Das macht auch GitHub Actions bei jedem Push. Ein Tag wie `v1.2.0` erzeugt zusätzlich ein Release mit der Jar; die Tag-Version muss zu `fabric.mod.json` passen:

```
git tag v1.2.0
git push origin v1.2.0
```

## Neu seit 1.0.0

| Tool | Funktion |
|---|---|
| `undo`, `undo_history` | Macht die letzten bis zu 20 Änderungen von `set_block`, `fill_blocks`, `place_blocks`, `place_structure` und `set_inventory_slot` (Container) rückgängig. Gespeichert wird im Arbeitsspeicher, bis zu 200.000 Blöcke. Nach einem Neustart ist der Verlauf weg. Entities, die `place_structure` mit `include_entities` gesetzt hat, entfernt `undo` ebenfalls. |
| `get_block` | Liefert jetzt den vollständigen Blockzustand (z. B. `facing`, `half`) und den Typ der Block-Entity. |
| `get_heightmap` | Oberflächenhöhe und oberster Block für bis zu 64 × 64 Spalten. |
| `read_region` | Liest einen Quader von bis zu 8192 Blöcken Schicht für Schicht, mit Palette der Blockzustände. |
| *(automatisch)* | Nicht geladene Chunks werden für jedes Tool vorübergehend geladen und danach wieder freigegeben. |
| `save_structure`, `place_structure`, `list_structures` | Vanilla-Strukturdateien (`.nbt`) speichern und platzieren, auch gedreht oder gespiegelt. Gespeichert wird unter `<Welt>/generated/<namespace>/structures/`. |
| `list_structures` mit `namespace`, `search`, `limit` | Filtert die Liste (Mods bringen oft Tausende Strukturen mit). Bei abgeschnittener Liste kommt die Anzahl pro Namensraum mit. |
| `run_command` mit `load_x1`/`load_z1`/`load_x2`/`load_z2` | Lädt den Bereich, solange der Befehl läuft. Damit klappen `clone`, `fill`, `setblock` und `place template` auch fern von Spielern, ohne `forceload` von Hand. |
| `get_container`, `set_inventory_slot` | Inhalt von Truhen und anderen Containern lesen, einzelne Slots in Containern oder Spieler-Inventaren setzen. |
| `list_registry` | Was es im Spiel gibt, auch aus Mods: Blöcke (mit ihren Zustandswerten wie `facing`), Items, Kreaturen, jede andere Registry (z. B. `enchantment`, `worldgen/biome`), installierte Mods (`mods`) und Kommandos mit Syntax (`commands`). Filter: `namespace` (Mod-ID) und `search` (Wörter in ID oder englischem Namen), Blättern mit `offset`. |
| *(automatisch)* | Beim Verbinden nennt der Mod der KI alle Mods, die Blöcke, Items oder Kreaturen hinzufügen, mit Beschreibung. Die KI soll deren Blöcke bevorzugen, wenn sie zur Aufgabe passen (z. B. Straßen-Mod beim Bau einer Straße). `get_server_status` zeigt die Namespaces zusätzlich als `content_mod_namespaces`. |
| `get_events` | Ereignisprotokoll seit einem Cursor: `join`, `leave`, `chat`, `death` (Spieler und benannte Mobs), `block_break` (durch Spieler), `dimension_change`. Der zurückgegebene Wert `next` wird beim nächsten Aufruf als `since` übergeben. Gespeichert werden die letzten 1000 Ereignisse im Arbeitsspeicher. `missed` zeigt an, dass ältere Ereignisse schon herausgefallen sind. Filter: `types` (z. B. `chat,death`). |

### HTTPS

HTTPS lässt sich in `config/mcpbridge.json` einschalten:

```json
"https": true,
"tlsNames": ["203.0.113.10"]
```

- **Zertifikat:** Beim Start erzeugt der Mod mit `keytool` aus der Java-Laufzeit ein selbstsigniertes Zertifikat (EC P-256, 10 Jahre gültig). Es gilt für `localhost`, `127.0.0.1`, die `bind`-Adresse und alle Einträge in `tlsNames`.
- **Dateien:** Der Schlüssel liegt in `config/mcpbridge/keystore.p12`. Das öffentliche Zertifikat für die Clients liegt in `config/mcpbridge/mcpbridge-cert.pem`.
- **Neu erzeugen:** Ändert sich `tlsNames` oder `bind`, wird das Zertifikat neu erzeugt. Die Clients brauchen danach die neue PEM-Datei.
- **Clients:** Sie müssen der PEM-Datei vertrauen. Für Node-basierte Clients (Claude Code, `mcp-remote` für Claude Desktop, Cursor, …) geht das über `NODE_EXTRA_CA_CERTS=<Pfad zur PEM-Datei>`. `connect-ai.ps1` richtet das automatisch ein.
- **Selbsttest ohne Minecraft:** `tools/TlsSelfTest.java` prüft Erzeugung, Namen, Handshake und Neuerzeugung.

Kleinigkeiten:
- `nearby_entities` sucht jetzt in einer Kugel statt in einem Würfel.
- `set_gamemode` meldet sich auch, wenn sich der Modus nicht ändert.
- Alle Tool-Beschreibungen und Meldungen sind auf Englisch.
- Die Versionsangabe „26.2“ ist aus den Anweisungen entfernt.
- Koordinaten mit Nachkommastellen werden korrekt abgerundet (vorher landete −1767,4 bei −1767 statt −1768).

## Testliste

Alle Tests in einer Einzelspielerwelt im Kreativmodus, an einem freien Platz:

1. `get_block` auf eine Tür → `properties` enthält `facing`, `half` und `hinge`.
2. `fill_blocks` mit 5 × 5 × 5 Stein → Meldung „125 blocks changed, undo available“. Danach `undo_history` und `undo` → der Stein ist weg, das Gelände wie vorher.
3. `place_blocks` mit Tür (beide Hälften) und Bett → `undo` stellt den vorherigen Zustand wieder her, ohne dass halbe Türen übrig bleiben.
4. Truhe setzen, `set_inventory_slot` (Slot 0, `minecraft:diamond`, 5) → `get_container` zeigt die 5 Diamanten. `undo` → die Truhe ist wieder leer, und es liegen keine Diamanten auf dem Boden.
5. `set_inventory_slot` mit `player` (Slot 40, `minecraft:shield`) → der Schild ist in der Nebenhand.
6. `get_heightmap` für 16 × 16 → Höhen und oberster Block passen zum Gelände.
7. `read_region` für ein kleines Gebäude → Palette und Schichten stimmen.
8. `save_structure` für ein Gebäude, dann `list_structures` → Name erscheint. `place_structure` daneben mit `rotation` 90 → gedrehte Kopie, `undo` entfernt sie wieder.
9. `get_block` / `fill_blocks` 2000 Blöcke entfernt (nicht geladener Chunk) → funktioniert. `run_command` `forceload query` zeigt danach keinen übrig gebliebenen Chunk.
10. `nearby_entities` Radius 5 → nichts weiter als 5 Blöcke entfernt.
11. `set_gamemode` auf den aktuellen Modus → Meldung „already in … mode“.
12. HTTPS: In `mcpbridge.json` `"https": true` setzen und Minecraft starten → im Log steht `MCP ready: https://…`, und `mcpbridge-cert.pem` existiert. Danach `connect-ai.ps1 -Ai claude-code -GameDir …` ausführen → Meldung „Minecraft responds“. Claude Code neu starten und ein Tool aufrufen.
13. HTTP-Anfrage an den HTTPS-Port (`curl http://127.0.0.1:25876/mcp`) → schlägt fehl. Es gibt keinen Rückfall auf unverschlüsseltes HTTP.
14. Ereignisse: etwas in den Chat schreiben, einen Block abbauen, in den Nether gehen und sterben. Danach `get_events` → `chat`, `block_break`, `dimension_change` und `death` mit Positionen. Ein zweiter Aufruf mit `since` = `next` liefert eine leere Liste. `types: "chat"` liefert nur Chat. Selbsttest ohne Minecraft: `tools/EventsSelfTest.java`.
15. `list_registry` mit `block` und `search: "oak stairs"` → `minecraft:oak_stairs` mit `properties` (`facing`, `half`, `shape`, `waterlogged`). `mods` → installierte Inhalts-Mods mit Anzahl Blöcke/Items. `commands` mit `search: "forceload"` → Syntaxzeilen.
16. Mit einem Inhalts-Mod (z. B. einem Straßen-Mod) installiert: Claude neu verbinden und nur „bau eine Straße“ sagen → Claude nennt den Mod von sich aus und baut mit dessen Blöcken.
17. `list_structures` mit `namespace: "mcp"` → nur die eigenen Strukturen; ohne Filter und mit `limit: 5` → `total` und `namespaces`.
18. Eine Struktur mit Rüstungsständer speichern (`include_entities: true`), mit `include_entities: true` platzieren, dann `undo` → Blöcke und Rüstungsständer sind weg, es liegen keine Items herum.
19. Weit weg von allen Spielern: `run_command` `setblock X Y Z minecraft:gold_block` ohne Ladebereich → „not loaded“; mit `load_x1..load_z2` um die Stelle → klappt. `forceload query` zeigt danach nichts Übriggebliebenes.
