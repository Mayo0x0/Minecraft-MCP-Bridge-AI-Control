package com.lilyan.mcpbridge;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.BlockPos.MutableBlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.world.Container;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;

public final class McpTools {
   public static final Map<String, McpTools.Tool> TOOLS = new LinkedHashMap<>();
   static final int MAX_REGION_BLOCKS = 8192;
   static final int MAX_HEIGHTMAP_COLUMNS = 4096;

   private McpTools() {
   }

   private static void reg(String name, String desc, JsonObject schema, McpTools.Handler h) {
      TOOLS.put(name, new McpTools.Tool(name, desc, schema, h));
   }

   private static JsonObject schema(String... props) {
      JsonObject s = new JsonObject();
      s.addProperty("type", "object");
      JsonObject p = new JsonObject();
      JsonArray req = new JsonArray();

      for (String spec : props) {
         boolean r = spec.startsWith("*");
         if (r) {
            spec = spec.substring(1);
         }

         String[] x = spec.split("\\|", 3);
         JsonObject o = new JsonObject();
         o.addProperty("type", x[1]);
         o.addProperty("description", x[2]);
         p.add(x[0], o);
         if (r) {
            req.add(x[0]);
         }
      }

      s.add("properties", p);
      if (!req.isEmpty()) {
         s.add("required", req);
      }

      return s;
   }

   private static String str(JsonObject a, String k) {
      return a.has(k) && !a.get(k).isJsonNull() ? a.get(k).getAsString() : null;
   }

   private static String req(JsonObject a, String k) {
      String v = str(a, k);
      if (v == null || v.isBlank()) {
         throw new IllegalArgumentException("Missing parameter: " + k);
      } else if (v.indexOf('\n') < 0 && v.indexOf('\r') < 0) {
         return v;
      } else {
         throw new IllegalArgumentException("Line breaks are not allowed in: " + k);
      }
   }

   private static double num(JsonObject a, String k) {
      if (a.has(k) && !a.get(k).isJsonNull()) {
         return a.get(k).getAsDouble();
      } else {
         throw new IllegalArgumentException("Missing parameter: " + k);
      }
   }

   private static int ix(JsonObject a, String k) {
      return (int)Math.floor(num(a, k));
   }

   private static int intv(JsonObject a, String k, int def) {
      return a.has(k) && !a.get(k).isJsonNull() ? a.get(k).getAsInt() : def;
   }

   private static boolean bool(JsonObject a, String k, boolean def) {
      return a.has(k) && !a.get(k).isJsonNull() ? a.get(k).getAsBoolean() : def;
   }

   private static String f(double d) {
      return String.format(Locale.ROOT, "%.2f", d);
   }

   private static String playerName(JsonObject a, String k) {
      String n = req(a, k);
      if (!n.matches("[A-Za-z0-9_.]{1,32}")) {
         throw new IllegalArgumentException("Invalid player name: " + n);
      } else {
         return n;
      }
   }

   private static ServerPlayer player(MinecraftServer s, String name) {
      ServerPlayer p = s.getPlayerList().getPlayerByName(name);
      if (p == null) {
         throw new IllegalArgumentException("Player not found (offline?): " + name);
      } else {
         return p;
      }
   }

   private static String in(JsonObject a) {
      String d = str(a, "dimension");
      if (d == null || d.isBlank()) {
         return "";
      } else if (!d.matches("[a-z0-9_:./-]+")) {
         throw new IllegalArgumentException("Invalid dimension: " + d);
      } else {
         return "execute in " + d + " run ";
      }
   }

   private static ServerLevel level(MinecraftServer s, JsonObject a) {
      String d = str(a, "dimension");
      if (d != null && !d.isBlank()) {
         for (ServerLevel l : s.getAllLevels()) {
            String id = l.dimension().identifier().toString();
            if (id.equals(d) || id.equals("minecraft:" + d)) {
               return l;
            }
         }

         throw new IllegalArgumentException("Unknown dimension: " + d);
      } else {
         return s.overworld();
      }
   }

   private static String itemId(ItemStack st) {
      return BuiltInRegistries.ITEM.getKey(st.getItem()).toString();
   }

   private static String blockId(BlockState st) {
      return BuiltInRegistries.BLOCK.getKey(st.getBlock()).toString();
   }

   private static BlockState parseBlock(ServerLevel l, String spec) {
      try {
         return BlockStateParser.parseForBlock(l.registryAccess().lookupOrThrow(Registries.BLOCK), spec, true).blockState();
      } catch (CommandSyntaxException e) {
         throw new IllegalArgumentException("Invalid block '" + spec + "': " + e.getMessage());
      }
   }

   @SuppressWarnings({"unchecked", "rawtypes"})
   private static String propValue(BlockState st, Property p) {
      return p.getName(st.getValue(p));
   }

   private static BlockPos pos(JsonObject a) {
      return new BlockPos(ix(a, "x"), ix(a, "y"), ix(a, "z"));
   }

   private static String xyz(BlockPos p) {
      return "(" + p.getX() + ", " + p.getY() + ", " + p.getZ() + ")";
   }

   static String run(MinecraftServer s, String cmd, String asPlayer, boolean checkBlock) {
      String c = cmd.trim();
      if (c.startsWith("/")) {
         c = c.substring(1);
      }

      if (c.isEmpty()) {
         throw new IllegalArgumentException("Empty command");
      }

      if (checkBlock) {
         if (!Config.allowCommands) {
            throw new IllegalStateException("run_command is disabled (allowCommands=false in the config)");
         }

         String first = c.split("\\s+")[0].toLowerCase(Locale.ROOT);
         if (Config.blockedCommands.contains(first)) {
            throw new IllegalStateException("Command blocked by the config: " + first);
         }
      }

      final List<String> out = new ArrayList<>();
      CommandSource src = new CommandSource() {
         public void sendSystemMessage(Component m) {
            out.add(m.getString());
         }

         public boolean acceptsSuccess() {
            return true;
         }

         public boolean acceptsFailure() {
            return true;
         }

         public boolean shouldInformAdmins() {
            return false;
         }
      };
      CommandSourceStack stack;
      if (asPlayer != null && !asPlayer.isBlank()) {
         ServerPlayer p = player(s, asPlayer);
         stack = new CommandSourceStack(src, p.position(), p.getRotationVector(), p.level(), LevelBasedPermissionSet.OWNER, s, p);
      } else {
         stack = new CommandSourceStack(src, Vec3.ZERO, Vec2.ZERO, s.overworld(), LevelBasedPermissionSet.OWNER, Component.literal("MCP"), s);
      }

      s.getCommands().performPrefixedCommand(stack, c);
      return out.isEmpty() ? "(command executed, no output)" : String.join("\n", out);
   }

   private static String cmd(MinecraftServer s, String c) {
      return run(s, c, null, false);
   }

   private static JsonObject playerJson(ServerPlayer p, boolean withInventory) {
      JsonObject o = new JsonObject();
      o.addProperty("name", p.getName().getString());
      o.addProperty("uuid", p.getUUID().toString());
      o.addProperty("dimension", p.level().dimension().identifier().toString());
      o.addProperty("x", Math.round(p.getX() * 100.0) / 100.0);
      o.addProperty("y", Math.round(p.getY() * 100.0) / 100.0);
      o.addProperty("z", Math.round(p.getZ() * 100.0) / 100.0);
      o.addProperty("yaw", Math.round(p.getYRot()));
      o.addProperty("pitch", Math.round(p.getXRot()));
      o.addProperty("health", p.getHealth());
      o.addProperty("food", p.getFoodData().getFoodLevel());
      o.addProperty("xp_level", p.experienceLevel);
      o.addProperty("gamemode", p.gameMode.getGameModeForPlayer().getName());
      o.addProperty("main_hand", itemId(p.getMainHandItem()));
      if (withInventory) {
         o.add("inventory", itemsJson(p.getInventory()));
      }

      return o;
   }

   private static JsonArray itemsJson(Container c) {
      JsonArray inv = new JsonArray();
      for (int i = 0; i < c.getContainerSize(); i++) {
         ItemStack st = c.getItem(i);
         if (!st.isEmpty()) {
            JsonObject e = new JsonObject();
            e.addProperty("slot", i);
            e.addProperty("item", itemId(st));
            e.addProperty("count", st.getCount());
            inv.add(e);
         }
      }
      return inv;
   }

   private static Container containerAt(ServerLevel l, BlockPos p) {
      BlockEntity be = l.getBlockEntity(p);
      if (be instanceof Container c) {
         return c;
      }
      throw new IllegalArgumentException("No container at " + xyz(p) + " (found " + blockId(l.getBlockState(p)) + ")");
   }

   private static Identifier structureId(String n) {
      if (!n.matches("([a-z0-9_.-]+:)?[a-z0-9_./-]+") || n.contains("..")) {
         throw new IllegalArgumentException("Invalid structure name (use lowercase letters, digits, _ - . /): " + n);
      }
      return n.contains(":") ? Identifier.parse(n) : Identifier.fromNamespaceAndPath("mcp", n);
   }

   private static Rotation rotation(String r) {
      return switch (r == null ? "0" : r.toLowerCase(Locale.ROOT)) {
         case "0", "none" -> Rotation.NONE;
         case "90", "clockwise_90" -> Rotation.CLOCKWISE_90;
         case "180", "clockwise_180" -> Rotation.CLOCKWISE_180;
         case "270", "counterclockwise_90" -> Rotation.COUNTERCLOCKWISE_90;
         default -> throw new IllegalArgumentException("Invalid rotation (0, 90, 180, 270): " + r);
      };
   }

   private static Mirror mirror(String m) {
      return switch (m == null ? "none" : m.toLowerCase(Locale.ROOT)) {
         case "none" -> Mirror.NONE;
         case "left_right" -> Mirror.LEFT_RIGHT;
         case "front_back" -> Mirror.FRONT_BACK;
         default -> throw new IllegalArgumentException("Invalid mirror (none, left_right, front_back): " + m);
      };
   }

   private static Heightmap.Types heightmapType(String t) {
      return switch (t == null ? "world_surface" : t.toLowerCase(Locale.ROOT)) {
         case "world_surface" -> Heightmap.Types.WORLD_SURFACE;
         case "motion_blocking" -> Heightmap.Types.MOTION_BLOCKING;
         case "motion_blocking_no_leaves" -> Heightmap.Types.MOTION_BLOCKING_NO_LEAVES;
         case "ocean_floor" -> Heightmap.Types.OCEAN_FLOOR;
         default -> throw new IllegalArgumentException("Invalid type (world_surface, motion_blocking, motion_blocking_no_leaves, ocean_floor): " + t);
      };
   }

   private static String fill(MinecraftServer s, JsonObject a) {
      String mode = str(a, "mode");
      if (mode != null && !List.of("replace", "hollow", "outline", "destroy", "keep").contains(mode)) {
         throw new IllegalArgumentException("Invalid mode: " + mode);
      }
      ServerLevel l = level(s, a);
      String block = req(a, "block");
      parseBlock(l, block);
      int x1 = ix(a, "x1"), y1 = ix(a, "y1"), z1 = ix(a, "z1"), x2 = ix(a, "x2"), y2 = ix(a, "y2"), z2 = ix(a, "z2");
      List<BlockPos> box = Edits.box(x1, y1, z1, x2, y2, z2);
      String command = in(a) + "fill " + x1 + " " + y1 + " " + z1 + " " + x2 + " " + y2 + " " + z2 + " " + block + (mode != null ? " " + mode : "");
      String label = "fill_blocks " + block + " " + xyz(new BlockPos(x1, y1, z1)) + "-" + xyz(new BlockPos(x2, y2, z2));
      return Edits.loaded(l, x1, z1, x2, z2, () -> Edits.tracked(l, label, box, () -> cmd(s, command)));
   }

   static {
      reg(
         "get_server_status",
         "Minecraft server status: version, players online, performance (ms per tick), dimensions, weather, time of day.",
         schema(),
         (s, a) -> {
            JsonObject o = new JsonObject();
            o.addProperty("version", s.getServerVersion());
            o.addProperty("singleplayer", s.isSingleplayer());
            o.addProperty("players_online", s.getPlayerList().getPlayerCount());
            o.addProperty("mspt", Math.round(s.getAverageTickTimeNanos() / 10000.0) / 100.0);
            o.addProperty("tick_count", s.getTickCount());
            JsonArray dims = new JsonArray();

            for (ServerLevel l : s.getAllLevels()) {
               dims.add(l.dimension().identifier().toString());
            }

            o.add("dimensions", dims);
            o.addProperty("raining", s.overworld().isRaining());
            o.addProperty("thundering", s.overworld().isThundering());
            o.addProperty("daytime", cmd(s, "time query day"));
            JsonArray mods = new JsonArray();
            RegistryInfo.contentCounts().keySet().forEach(mods::add);
            o.add("content_mod_namespaces", mods);
            return o;
         }
      );
      reg(
         "list_registry",
         "What exists in this game, including modded content: blocks (with their state properties), items, entity types, any other registry (enchantment, worldgen/biome ...), installed mods, or commands (with syntax). Filter with namespace (mod id) and search (words matched against id and English name). Use it before building with modded blocks or using unfamiliar commands.",
         schema(
            "*registry|string|block, item, entity_type, enchantment, worldgen/biome, ... or: mods, commands, registries (lists registry ids)",
            "namespace|string|Only entries of this namespace, e.g. a mod id (registries only)",
            "search|string|Words that must all appear in id or name, e.g. 'road sign'",
            "offset|integer|Skip this many results (paging, default 0)",
            "limit|integer|Max results (default 200, max 1000)",
            "all|boolean|registry=mods: also list library mods without own content (default false)"
         ),
         (s, a) -> RegistryInfo.list(
            s, req(a, "registry"), str(a, "namespace"), str(a, "search"), Math.max(0, intv(a, "offset", 0)), Math.max(1, Math.min(1000, intv(a, "limit", 200))), bool(a, "all", false)
         )
      );
      reg("list_players", "Lists online players with position, dimension and health.", schema(), (s, a) -> {
         JsonArray arr = new JsonArray();

         for (ServerPlayer p : s.getPlayerList().getPlayers()) {
            arr.add(playerJson(p, false));
         }

         return arr;
      });
      reg(
         "get_player_info",
         "Detailed player info: position, health, food, game mode and full inventory with slot numbers.",
         schema("*player|string|Player name"),
         (s, a) -> playerJson(player(s, playerName(a, "player")), true)
      );
      reg(
         "run_command",
         "Runs any Minecraft command (without the /) with full permissions and returns its output. E.g. 'time set day', 'summon minecraft:creeper 0 70 0', 'effect give Steve speed 60 2'. as_player = run as this player (for ~ ~ ~ and @s); without it use explicit coordinates. Changes made with run_command are NOT recorded for undo. Commands like clone, fill, setblock or place fail with 'not loaded' far from players: then pass load_x1/load_z1/load_x2/load_z2 (block coordinates, max " + Edits.MAX_CHUNKS + " chunks) and the area is loaded while the command runs.",
         schema(
            "*command|string|The command, without the /",
            "as_player|string|Player who runs it (optional)",
            "load_x1|integer|Load area X1 (optional, all four or none)",
            "load_z1|integer|Load area Z1",
            "load_x2|integer|Load area X2",
            "load_z2|integer|Load area Z2",
            "dimension|string|Dimension of the load area (optional; the command itself still needs 'execute in' for other dimensions)"
         ),
         (s, a) -> {
            if (!a.has("load_x1")) {
               return run(s, req(a, "command"), str(a, "as_player"), true);
            }
            return Edits.loaded(level(s, a), ix(a, "load_x1"), ix(a, "load_z1"), ix(a, "load_x2"), ix(a, "load_z2"), () -> run(s, req(a, "command"), str(a, "as_player"), true));
         }
      );
      reg(
         "send_chat",
         "Sends a chat message (to everyone, or to one player).",
         schema("*message|string|The message", "player|string|Recipient (otherwise everyone)"),
         (s, a) -> {
            Component c = Component.literal("[AI] " + req(a, "message"));
            String to = str(a, "player");
            if (to != null && !to.isBlank()) {
               player(s, to).sendSystemMessage(c);
            } else {
               s.getPlayerList().broadcastSystemMessage(c, false);
            }

            return "Message sent";
         }
      );
      reg(
         "get_recent_chat",
         "Most recent chat messages written by players (to react to what they say).",
         schema("limit|integer|Number of messages (default 20, max 100)"),
         (s, a) -> {
            int n = Math.max(1, Math.min(100, intv(a, "limit", 20)));
            List<String> all = new ArrayList<>(McpBridgeMod.CHAT);
            List<String> sub = all.subList(Math.max(0, all.size() - n), all.size());
            return sub.isEmpty() ? "(no messages)" : String.join("\n", sub);
         }
      );
      reg(
         "get_events",
         "Game events since a cursor: join, leave, chat, death (players and named mobs), block_break (by players), dimension_change. Pass the returned 'next' as 'since' on the next call to get only new events. 'missed' means older events fell out of the buffer (last "
            + Events.MAX
            + " kept, in memory only).",
         schema(
            "since|integer|Return events with an id greater than this (default 0 = everything kept)",
            "types|string|Comma-separated event types to include (default all)",
            "limit|integer|Max events (default 100, max 500)"
         ),
         (s, a) -> {
            Set<String> types = new HashSet<>();
            String t = str(a, "types");
            if (t != null) {
               for (String x : t.split(",")) {
                  if (!x.isBlank()) {
                     types.add(x.trim().toLowerCase(Locale.ROOT));
                  }
               }
            }
            long since = a.has("since") && !a.get("since").isJsonNull() ? a.get("since").getAsLong() : 0L;
            return Events.since(since, types, Math.max(1, Math.min(500, intv(a, "limit", 100))));
         }
      );
      reg(
         "teleport_player",
         "Teleports a player to coordinates (optional dimension: overworld, the_nether, the_end).",
         schema("*player|string|Player", "*x|number|X", "*y|number|Y", "*z|number|Z", "dimension|string|Dimension (optional)"),
         (s, a) -> cmd(s, in(a) + "tp " + playerName(a, "player") + " " + f(num(a, "x")) + " " + f(num(a, "y")) + " " + f(num(a, "z")))
      );
      reg(
         "give_item",
         "Gives an item to a player (added to free inventory slots). To set a specific slot use set_inventory_slot.",
         schema("*player|string|Player", "*item|string|Item id, e.g. minecraft:diamond_sword", "count|integer|Amount (default 1)"),
         (s, a) -> cmd(s, "give " + playerName(a, "player") + " " + req(a, "item") + " " + Math.max(1, intv(a, "count", 1)))
      );
      reg(
         "set_gamemode",
         "Changes a player's game mode.",
         schema("*player|string|Player", "*mode|string|survival, creative, adventure or spectator"),
         (s, a) -> {
            String m = req(a, "mode").toLowerCase(Locale.ROOT);
            if (!List.of("survival", "creative", "adventure", "spectator").contains(m)) {
               throw new IllegalArgumentException("Invalid mode: " + m);
            }
            String name = playerName(a, "player");
            ServerPlayer p = player(s, name);
            if (p.gameMode.getGameModeForPlayer().getName().equals(m)) {
               return name + " is already in " + m + " mode (unchanged).";
            }
            String out = cmd(s, "gamemode " + m + " " + name);
            return out.startsWith("(command executed") ? name + " is now in " + m + " mode." : out;
         }
      );
      reg(
         "set_time",
         "Sets the time of day: day, noon, night, midnight or a number of ticks.",
         schema("*time|string|day, noon, night, midnight or ticks"),
         (s, a) -> {
            String tx = req(a, "time");
            if (!tx.matches("[a-z0-9]+")) {
               throw new IllegalArgumentException("Invalid time");
            } else {
               return cmd(s, "time set " + tx);
            }
         }
      );
      reg("set_weather", "Changes the weather.", schema("*weather|string|clear, rain or thunder", "duration|integer|Duration in seconds (optional)"), (s, a) -> {
         String w = req(a, "weather").toLowerCase(Locale.ROOT);
         if (!List.of("clear", "rain", "thunder").contains(w)) {
            throw new IllegalArgumentException("Invalid weather: " + w);
         }

         int d = intv(a, "duration", 0);
         return cmd(s, "weather " + w + (d > 0 ? " " + d : ""));
      });
      reg(
         "get_block",
         "Reads the block at a position, including its block state properties (e.g. facing, half) and block entity type. Unloaded chunks are loaded automatically.",
         schema("*x|integer|X", "*y|integer|Y", "*z|integer|Z", "dimension|string|Dimension (optional)"),
         (s, a) -> {
            ServerLevel l = level(s, a);
            BlockPos bp = pos(a);
            return Edits.loaded(l, bp, bp, () -> {
               BlockState st = l.getBlockState(bp);
               JsonObject o = new JsonObject();
               o.addProperty("block", blockId(st));
               o.addProperty("state", BlockStateParser.serialize(st));
               JsonObject props = new JsonObject();
               for (Property<?> p : st.getProperties()) {
                  props.addProperty(p.getName(), propValue(st, p));
               }
               o.add("properties", props);
               BlockEntity be = l.getBlockEntity(bp);
               if (be != null) {
                  o.addProperty("block_entity", BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(be.getType()).toString());
                  if (be instanceof Container c) {
                     o.addProperty("container_slots", c.getContainerSize());
                  }
               }
               return o;
            });
         }
      );
      reg(
         "set_block",
         "Places a block (e.g. minecraft:diamond_block or minecraft:oak_stairs[facing=north]). Recorded for undo.",
         schema("*x|integer|X", "*y|integer|Y", "*z|integer|Z", "*block|string|Block", "dimension|string|Dimension (optional)"),
         (s, a) -> {
            ServerLevel l = level(s, a);
            BlockPos bp = pos(a);
            String block = req(a, "block");
            parseBlock(l, block);
            String command = in(a) + "setblock " + bp.getX() + " " + bp.getY() + " " + bp.getZ() + " " + block;
            return Edits.loaded(l, bp, bp, () -> Edits.tracked(l, "set_block " + block + " at " + xyz(bp), List.of(bp), () -> cmd(s, command)));
         }
      );
      reg(
         "fill_blocks",
         "Fills a cuboid with a block (max 32768 blocks). Use 'minecraft:air' to dig. Recorded for undo.",
         schema(
            "*x1|integer|X1",
            "*y1|integer|Y1",
            "*z1|integer|Z1",
            "*x2|integer|X2",
            "*y2|integer|Y2",
            "*z2|integer|Z2",
            "*block|string|Block",
            "mode|string|replace (default), hollow, outline, destroy, keep",
            "dimension|string|Dimension (optional)"
         ),
         McpTools::fill
      );
      JsonObject pb = schema("*blocks|array|List of {x,y,z,block} (max 1000)", "dimension|string|Dimension (optional)");
      JsonObject items = new JsonObject();
      items.addProperty("type", "object");
      JsonObject ip = new JsonObject();

      for (String k : new String[]{"x", "y", "z"}) {
         JsonObject t = new JsonObject();
         t.addProperty("type", "integer");
         ip.add(k, t);
      }

      JsonObject bt = new JsonObject();
      bt.addProperty("type", "string");
      ip.add("block", bt);
      items.add("properties", ip);
      pb.getAsJsonObject("properties").getAsJsonObject("blocks").add("items", items);
      reg(
         "place_blocks",
         "Places many individual blocks at once (for building structures). Max 1000 blocks, placed in list order. The whole call is one undo step.",
         pb,
         (s, a) -> {
            JsonArray arr = a.getAsJsonArray("blocks");
            if (arr == null || arr.size() > 1000) {
               throw new IllegalArgumentException("blocks missing or more than 1000");
            }
            ServerLevel l = level(s, a);
            String prefix = in(a);
            List<BlockPos> positions = new ArrayList<>();
            List<String> commands = new ArrayList<>();
            List<String> errors = new ArrayList<>();
            int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;

            for (JsonElement e : arr) {
               JsonObject b = e.getAsJsonObject();
               BlockPos bp = pos(b);
               String block = req(b, "block");
               try {
                  parseBlock(l, block);
               } catch (IllegalArgumentException ex) {
                  if (errors.size() < 10) {
                     errors.add(xyz(bp) + ": " + ex.getMessage());
                  }
                  continue;
               }
               positions.add(bp);
               commands.add(prefix + "setblock " + bp.getX() + " " + bp.getY() + " " + bp.getZ() + " " + block);
               minX = Math.min(minX, bp.getX());
               maxX = Math.max(maxX, bp.getX());
               minZ = Math.min(minZ, bp.getZ());
               maxZ = Math.max(maxZ, bp.getZ());
            }

            int failed = arr.size() - positions.size();
            if (positions.isEmpty()) {
               return "0 blocks placed, " + failed + " invalid" + (errors.isEmpty() ? "" : "\n" + String.join("\n", errors));
            }
            int bx1 = minX, bz1 = minZ, bx2 = maxX, bz2 = maxZ;
            String report = Edits.loaded(l, bx1, bz1, bx2, bz2, () -> Edits.tracked(l, "place_blocks (" + positions.size() + " blocks)", positions, () -> {
               commands.forEach(c -> cmd(s, c));
               return positions.size() + " blocks processed, " + failed + " invalid";
            }));
            return errors.isEmpty() ? report : report + "\n" + String.join("\n", errors);
         }
      );
      reg(
         "scan_area",
         "Counts blocks (excluding air) in a cube around a point, radius max 10. For positions use read_region or get_heightmap.",
         schema(
            "*x|integer|Center X",
            "*y|integer|Center Y",
            "*z|integer|Center Z",
            "radius|integer|Radius (default 5, max 10)",
            "dimension|string|Dimension (optional)"
         ),
         (s, a) -> {
            ServerLevel l = level(s, a);
            int r = Math.max(1, Math.min(10, intv(a, "radius", 5)));
            int cx = ix(a, "x");
            int cy = ix(a, "y");
            int cz = ix(a, "z");
            return Edits.loaded(l, cx - r, cz - r, cx + r, cz + r, () -> {
               Map<String, Integer> counts = new TreeMap<>();
               MutableBlockPos m = new MutableBlockPos();

               for (int dx = -r; dx <= r; dx++) {
                  for (int dy = -r; dy <= r; dy++) {
                     for (int dz = -r; dz <= r; dz++) {
                        BlockState st = l.getBlockState(m.set(cx + dx, cy + dy, cz + dz));
                        if (!st.isAir()) {
                           counts.merge(blockId(st), 1, Integer::sum);
                        }
                     }
                  }
               }

               JsonObject o = new JsonObject();
               JsonObject c = new JsonObject();
               counts.forEach(c::addProperty);
               o.add("blocks", c);
               return o;
            });
         }
      );
      reg(
         "nearby_entities",
         "Lists entities (mobs, items, players...) within a sphere around a player or a point. Radius max 64.",
         schema(
            "player|string|Center = this player",
            "x|number|Center X (if no player)",
            "y|number|Center Y",
            "z|number|Center Z",
            "radius|number|Radius (default 16, max 64)",
            "dimension|string|Dimension (with coordinates)"
         ),
         (s, a) -> {
            String pn = str(a, "player");
            ServerLevel l;
            Vec3 c;
            if (pn != null && !pn.isBlank()) {
               ServerPlayer p = player(s, pn);
               l = p.level();
               c = p.position();
            } else {
               l = level(s, a);
               c = new Vec3(num(a, "x"), num(a, "y"), num(a, "z"));
            }

            double r = Math.max(1.0, Math.min(64.0, a.has("radius") ? a.get("radius").getAsDouble() : 16.0));
            AABB box = new AABB(c.x - r, c.y - r, c.z - r, c.x + r, c.y + r, c.z + r);
            List<Entity> list = l.getEntities((Entity)null, box, ex -> ex.distanceToSqr(c) <= r * r);
            list.sort((e1, e2) -> Double.compare(e1.distanceToSqr(c), e2.distanceToSqr(c)));
            JsonArray arr = new JsonArray();

            for (Entity e : list) {
               if (arr.size() >= 100) {
                  break;
               }

               JsonObject o = new JsonObject();
               o.addProperty("type", BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).toString());
               o.addProperty("name", e.getName().getString());
               o.addProperty("x", Math.round(e.getX() * 10.0) / 10.0);
               o.addProperty("y", Math.round(e.getY() * 10.0) / 10.0);
               o.addProperty("z", Math.round(e.getZ() * 10.0) / 10.0);
               o.addProperty("distance", Math.round(Math.sqrt(e.distanceToSqr(c)) * 10.0) / 10.0);
               if (e instanceof LivingEntity le) {
                  o.addProperty("health", le.getHealth());
               }

               arr.add(o);
            }

            return arr;
         }
      );
      reg(
         "spawn_entity",
         "Spawns an entity (e.g. minecraft:zombie). Not recorded for undo.",
         schema("*entity|string|Entity id", "*x|number|X", "*y|number|Y", "*z|number|Z", "dimension|string|Dimension (optional)"),
         (s, a) -> cmd(s, in(a) + "summon " + req(a, "entity") + " " + f(num(a, "x")) + " " + f(num(a, "y")) + " " + f(num(a, "z")))
      );

      // ---------- undo ----------
      reg(
         "undo",
         "Reverts the most recent block edits made with set_block, fill_blocks, place_blocks, place_structure or set_inventory_slot on a container (last "
            + Edits.MAX_STEPS
            + " steps, kept in memory until the server restarts). Also removes entities that place_structure added with include_entities. Does not revert run_command, other spawned entities or player inventories.",
         schema("steps|integer|How many edits to revert (default 1, max " + Edits.MAX_STEPS + ")"),
         (s, a) -> {
            int n = Math.max(1, Math.min(Edits.MAX_STEPS, intv(a, "steps", 1)));
            List<String> done = new ArrayList<>();
            for (int i = 0; i < n; i++) {
               String r = Edits.undoLast(s);
               if (r == null) {
                  break;
               }
               done.add("Undone: " + r);
            }
            return done.isEmpty() ? "Nothing to undo." : String.join("\n", done);
         }
      );
      reg("undo_history", "Lists the edits that can be undone, newest first.", schema(), (s, a) -> {
         List<Edits.Snapshot> h = Edits.history();
         JsonArray arr = new JsonArray();
         long now = System.currentTimeMillis();
         for (int i = h.size() - 1; i >= 0; i--) {
            Edits.Snapshot snap = h.get(i);
            JsonObject o = new JsonObject();
            o.addProperty("step", h.size() - i);
            o.addProperty("edit", snap.label());
            o.addProperty("dimension", snap.dimension().identifier().toString());
            o.addProperty("blocks", snap.entries().size());
            if (!snap.entities().isEmpty()) {
               o.addProperty("entities", snap.entities().size());
            }
            o.addProperty("seconds_ago", (now - snap.time()) / 1000);
            arr.add(o);
         }
         return arr;
      });

      // ---------- backups (Just Enough Backups mod) ----------
      reg(
         "list_backups",
         "Lists the world backups made by the Just Enough Backups mod, newest first (id, type full/partial/differential, creation time). Use an id with restore_area.",
         schema("limit|integer|Max backups, newest first (default 20)"),
         (s, a) -> {
            List<Backups.Backup> all = Backups.list(s);
            JsonObject o = new JsonObject();
            o.addProperty("total", all.size());
            o.add("backups", Backups.json(all.subList(0, Math.min(all.size(), Math.max(1, intv(a, "limit", 20))))));
            return o;
         }
      );
      reg(
         "restore_area",
         "Restores part of the world from a Just Enough Backups backup without a restart: compares the box with the backup and puts back only the blocks that differ (including chest contents and other block entities). "
            + "Also respawns entities (animals, item frames, armor stands, ...) that were in the box in the backup and no longer exist; entities that still exist are left alone. "
            + "Everything in the box that changed since the backup is reset, also wanted changes. "
            + "First call with dry_run true and tell the user how many blocks and entities would change; then run it. Recorded for undo (undo also removes the respawned entities). Max "
            + Backups.MAX_VOLUME + " blocks volume, " + Edits.MAX_CHUNKS + " chunks and " + Edits.MAX_BLOCKS + " changed blocks.",
         schema(
            "*x1|integer|X1",
            "*y1|integer|Y1",
            "*z1|integer|Z1",
            "*x2|integer|X2",
            "*y2|integer|Y2",
            "*z2|integer|Z2",
            "backup|string|Backup id from list_backups (default: the newest)",
            "dry_run|boolean|Only count what would change (default false)",
            "entities|boolean|Also respawn missing entities (default true)",
            "dimension|string|Dimension (optional)"
         ),
         (s, a) -> {
            ServerLevel l = level(s, a);
            int x1 = ix(a, "x1"), y1 = ix(a, "y1"), z1 = ix(a, "z1"), x2 = ix(a, "x2"), y2 = ix(a, "y2"), z2 = ix(a, "z2");
            boolean withEntities = bool(a, "entities", true);
            long vol = (long)(Math.abs(x2 - x1) + 1) * (Math.abs(y2 - y1) + 1) * (Math.abs(z2 - z1) + 1);
            if (vol > Backups.MAX_VOLUME) {
               throw new IllegalArgumentException("Area has " + vol + " blocks, max " + Backups.MAX_VOLUME);
            }
            List<Backups.Backup> all = Backups.list(s);
            Backups.Backup b = Backups.find(all, str(a, "backup"));
            List<Backups.Backup> chain = Backups.chain(all, b);
            boolean dry = bool(a, "dry_run", false);
            Map<String, Integer> skipped = new TreeMap<>();
            List<net.minecraft.world.level.ChunkPos> pending = new ArrayList<>();
            Object result = Edits.loaded(l, x1, z1, x2, z2, () -> {
               List<Edits.Entry> diff;
               List<net.minecraft.nbt.CompoundTag> missing;
               try {
                  diff = Backups.diff(l, chain, x1, y1, z1, x2, y2, z2, skipped);
                  missing = withEntities ? Backups.missingEntities(l, chain, x1, y1, z1, x2, y2, z2, skipped, pending) : List.of();
               } catch (java.io.IOException e) {
                  throw new java.io.UncheckedIOException("Reading backup " + b.id() + " failed: " + e.getMessage(), e);
               }
               JsonObject o = new JsonObject();
               o.addProperty("backup", b.id());
               o.addProperty("backup_created", b.createdAt());
               o.addProperty("blocks_differing", diff.size());
               o.add("blocks_to_restore", Backups.summary(diff));
               o.addProperty("entities_missing", missing.size());
               if (!missing.isEmpty()) {
                  o.add("entities_to_respawn", Backups.entitySummary(missing));
               }
               if (!skipped.isEmpty()) {
                  JsonObject sk = new JsonObject();
                  skipped.forEach(sk::addProperty);
                  o.add("skipped", sk);
               }
               if (!pending.isEmpty()) {
                  // restoring blocks now and entities later would split it into two undo steps; wait for the entities instead
                  o.addProperty("result", s.getPlayerCount() == 0
                     ? "Nothing changed: no player is online, so the server is paused and does not load entities. Ask a player to join, or pass entities false to restore blocks only."
                     : "Entities of " + pending.size() + " chunks are still loading, nothing changed. Call restore_area again in about 5 seconds" + (dry ? " for the full count." : "."));
                  return o;
               }
               if (dry || diff.isEmpty() && missing.isEmpty()) {
                  o.addProperty("result", diff.isEmpty() && missing.isEmpty() ? "Nothing to restore, the area matches the backup." : "Dry run, nothing changed.");
                  return o;
               }
               if (diff.size() > Edits.MAX_BLOCKS) {
                  throw new IllegalArgumentException(diff.size() + " blocks differ, max " + Edits.MAX_BLOCKS + ". Restore a smaller area.");
               }
               List<BlockPos> positions = diff.stream().map(Edits.Entry::pos).toList();
               AABB entityBox = new AABB(Math.min(x1, x2), Math.min(y1, y2), Math.min(z1, z2), Math.max(x1, x2) + 1, Math.max(y1, y2) + 1, Math.max(z1, z2) + 1).inflate(1);
               o.addProperty("result", Edits.tracked(l, "restore_area from backup " + b.id(), positions, entityBox, () -> {
                  Edits.write(l, diff); // blocks first, so item frames find their wall
                  int spawned = Backups.spawn(l, missing);
                  return "Restored " + diff.size() + " blocks and respawned " + spawned + " of " + missing.size() + " entities from backup " + b.id();
               }));
               return o;
            });
            if (!pending.isEmpty() && s.getPlayerCount() > 0) {
               Edits.keepLoaded(l, pending, 30_000); // enough for the entities to load and a second call
            }
            return result;
         }
      );

      // ---------- terrain / region reading ----------
      reg(
         "get_heightmap",
         "Surface heights and top blocks for an area (max " + MAX_HEIGHTMAP_COLUMNS + " columns, e.g. 64x64). rows[i] is z = z1+i, values left to right are x = x1.. ; height = y of the first free block above the surface, so the top block is at height-1. top_rows index into top_palette.",
         schema(
            "*x1|integer|X1",
            "*z1|integer|Z1",
            "*x2|integer|X2",
            "*z2|integer|Z2",
            "type|string|world_surface (default), motion_blocking, motion_blocking_no_leaves (ignores trees), ocean_floor (ignores water)",
            "dimension|string|Dimension (optional)"
         ),
         (s, a) -> {
            ServerLevel l = level(s, a);
            Heightmap.Types type = heightmapType(str(a, "type"));
            int x1 = Math.min(ix(a, "x1"), ix(a, "x2")), x2 = Math.max(ix(a, "x1"), ix(a, "x2"));
            int z1 = Math.min(ix(a, "z1"), ix(a, "z2")), z2 = Math.max(ix(a, "z1"), ix(a, "z2"));
            long cols = (long)(x2 - x1 + 1) * (z2 - z1 + 1);
            if (cols > MAX_HEIGHTMAP_COLUMNS) {
               throw new IllegalArgumentException("Area has " + cols + " columns, max " + MAX_HEIGHTMAP_COLUMNS);
            }
            return Edits.loaded(l, x1, z1, x2, z2, () -> {
               Map<String, Integer> palette = new LinkedHashMap<>();
               JsonArray rows = new JsonArray();
               JsonArray tops = new JsonArray();
               int min = Integer.MAX_VALUE, max = Integer.MIN_VALUE;
               MutableBlockPos m = new MutableBlockPos();
               for (int z = z1; z <= z2; z++) {
                  StringBuilder hr = new StringBuilder();
                  StringBuilder tr = new StringBuilder();
                  for (int x = x1; x <= x2; x++) {
                     int h = l.getHeight(type, x, z);
                     min = Math.min(min, h);
                     max = Math.max(max, h);
                     String top = h > l.getMinY() ? blockId(l.getBlockState(m.set(x, h - 1, z))) : "minecraft:void_air";
                     int idx = palette.computeIfAbsent(top, k -> palette.size());
                     if (x > x1) {
                        hr.append(' ');
                        tr.append(' ');
                     }
                     hr.append(h);
                     tr.append(idx);
                  }
                  rows.add(hr.toString());
                  tops.add(tr.toString());
               }
               JsonObject o = new JsonObject();
               o.addProperty("x1", x1);
               o.addProperty("z1", z1);
               o.addProperty("x2", x2);
               o.addProperty("z2", z2);
               o.addProperty("type", type.name().toLowerCase(Locale.ROOT));
               o.addProperty("min_height", min);
               o.addProperty("max_height", max);
               o.add("rows", rows);
               JsonArray pal = new JsonArray();
               palette.keySet().forEach(pal::add);
               o.add("top_palette", pal);
               o.add("top_rows", tops);
               return o;
            });
         }
      );
      reg(
         "read_region",
         "Returns every block of a cuboid layer by layer (max " + MAX_REGION_BLOCKS + " blocks, e.g. 20x20x20), to 'see' builds exactly. layers go from y1 upwards; in each layer rows[i] is z = z1+i and values left to right are x = x1.. ; numbers index into palette (full block states).",
         schema("*x1|integer|X1", "*y1|integer|Y1", "*z1|integer|Z1", "*x2|integer|X2", "*y2|integer|Y2", "*z2|integer|Z2", "dimension|string|Dimension (optional)"),
         (s, a) -> {
            ServerLevel l = level(s, a);
            int x1 = Math.min(ix(a, "x1"), ix(a, "x2")), x2 = Math.max(ix(a, "x1"), ix(a, "x2"));
            int y1 = Math.min(ix(a, "y1"), ix(a, "y2")), y2 = Math.max(ix(a, "y1"), ix(a, "y2"));
            int z1 = Math.min(ix(a, "z1"), ix(a, "z2")), z2 = Math.max(ix(a, "z1"), ix(a, "z2"));
            long vol = (long)(x2 - x1 + 1) * (y2 - y1 + 1) * (z2 - z1 + 1);
            if (vol > MAX_REGION_BLOCKS) {
               throw new IllegalArgumentException("Region has " + vol + " blocks, max " + MAX_REGION_BLOCKS);
            }
            return Edits.loaded(l, x1, z1, x2, z2, () -> {
               Map<BlockState, Integer> palette = new LinkedHashMap<>();
               JsonArray layers = new JsonArray();
               MutableBlockPos m = new MutableBlockPos();
               for (int y = y1; y <= y2; y++) {
                  JsonArray rows = new JsonArray();
                  for (int z = z1; z <= z2; z++) {
                     StringBuilder r = new StringBuilder();
                     for (int x = x1; x <= x2; x++) {
                        int idx = palette.computeIfAbsent(l.getBlockState(m.set(x, y, z)), k -> palette.size());
                        if (x > x1) {
                           r.append(' ');
                        }
                        r.append(idx);
                     }
                     rows.add(r.toString());
                  }
                  JsonObject layer = new JsonObject();
                  layer.addProperty("y", y);
                  layer.add("rows", rows);
                  layers.add(layer);
               }
               JsonObject o = new JsonObject();
               o.addProperty("x1", x1);
               o.addProperty("y1", y1);
               o.addProperty("z1", z1);
               o.addProperty("x2", x2);
               o.addProperty("y2", y2);
               o.addProperty("z2", z2);
               JsonArray pal = new JsonArray();
               palette.keySet().forEach(st -> pal.add(BlockStateParser.serialize(st)));
               o.add("palette", pal);
               o.add("layers", layers);
               return o;
            });
         }
      );

      // ---------- structures (vanilla .nbt, same as structure blocks) ----------
      reg(
         "save_structure",
         "Saves a cuboid (blocks, container contents, optionally entities) as a structure file <world>/generated/<namespace>/structures/<name>.nbt. Structure void blocks are skipped.",
         schema(
            "*name|string|Structure name, e.g. house or mcp:houses/small (default namespace mcp)",
            "*x1|integer|X1",
            "*y1|integer|Y1",
            "*z1|integer|Z1",
            "*x2|integer|X2",
            "*y2|integer|Y2",
            "*z2|integer|Z2",
            "include_entities|boolean|Also save entities (default false)",
            "dimension|string|Dimension (optional)"
         ),
         (s, a) -> {
            ServerLevel l = level(s, a);
            Identifier id = structureId(req(a, "name"));
            int x1 = Math.min(ix(a, "x1"), ix(a, "x2")), x2 = Math.max(ix(a, "x1"), ix(a, "x2"));
            int y1 = Math.min(ix(a, "y1"), ix(a, "y2")), y2 = Math.max(ix(a, "y1"), ix(a, "y2"));
            int z1 = Math.min(ix(a, "z1"), ix(a, "z2")), z2 = Math.max(ix(a, "z1"), ix(a, "z2"));
            long vol = (long)(x2 - x1 + 1) * (y2 - y1 + 1) * (z2 - z1 + 1);
            if (vol > Edits.MAX_BLOCKS) {
               throw new IllegalArgumentException("Structure has " + vol + " blocks, max " + Edits.MAX_BLOCKS);
            }
            StructureTemplateManager mgr = s.getStructureTemplateManager();
            return Edits.loaded(l, x1, z1, x2, z2, () -> {
               StructureTemplate t = mgr.getOrCreate(id);
               t.fillFromWorld(l, new BlockPos(x1, y1, z1), new BlockPos(x2 - x1 + 1, y2 - y1 + 1, z2 - z1 + 1), bool(a, "include_entities", false), List.of(Blocks.STRUCTURE_VOID));
               t.setAuthor("mcp");
               if (!mgr.save(id)) {
                  throw new IllegalStateException("Could not write structure file for " + id);
               }
               return "Saved structure " + id + " (" + (x2 - x1 + 1) + "x" + (y2 - y1 + 1) + "x" + (z2 - z1 + 1) + ")";
            });
         }
      );
      reg(
         "place_structure",
         "Places a saved structure (from save_structure, a structure block or a data pack) with its minimum corner at x,y,z. Rotation turns around that corner. Recorded for undo, including entities placed with include_entities.",
         schema(
            "*name|string|Structure name, e.g. house or minecraft:igloo/top",
            "*x|integer|X",
            "*y|integer|Y",
            "*z|integer|Z",
            "rotation|string|0 (default), 90, 180 or 270 degrees clockwise",
            "mirror|string|none (default), left_right or front_back",
            "include_entities|boolean|Also place saved entities (default false)",
            "dimension|string|Dimension (optional)"
         ),
         (s, a) -> {
            ServerLevel l = level(s, a);
            Identifier id = structureId(req(a, "name"));
            StructureTemplate t = s.getStructureTemplateManager().get(id).orElseThrow(() -> new IllegalArgumentException("Structure not found: " + id));
            BlockPos at = pos(a);
            StructurePlaceSettings settings = new StructurePlaceSettings()
               .setRotation(rotation(str(a, "rotation")))
               .setMirror(mirror(str(a, "mirror")))
               .setIgnoreEntities(!bool(a, "include_entities", false));
            BoundingBox bb = t.getBoundingBox(settings, at);
            List<BlockPos> box = Edits.box(bb.minX(), bb.minY(), bb.minZ(), bb.maxX(), bb.maxY(), bb.maxZ());
            String size = bb.getXSpan() + "x" + bb.getYSpan() + "x" + bb.getZSpan();
            AABB entityBox = bool(a, "include_entities", false) ? AABB.of(bb).inflate(1) : null;
            return Edits.loaded(l, bb.minX(), bb.minZ(), bb.maxX(), bb.maxZ(), () -> Edits.tracked(l, "place_structure " + id + " at " + xyz(at), box, entityBox, () -> {
               if (!t.placeInWorld(l, at, at, settings, l.getRandom(), Block.UPDATE_CLIENTS)) {
                  throw new IllegalStateException("Structure " + id + " could not be placed (empty?)");
               }
               return "Placed " + id + " at " + xyz(at) + ", size " + size + ", occupies " + xyz(new BlockPos(bb.minX(), bb.minY(), bb.minZ())) + "-" + xyz(new BlockPos(bb.maxX(), bb.maxY(), bb.maxZ()));
            }));
         }
      );
      reg(
         "list_structures",
         "Lists saved structures that can be placed. Mods ship many structures: filter with namespace (e.g. mcp for your own saves) and/or search. The result has total, the structures shown and, when cut off, counts per namespace.",
         schema(
            "namespace|string|Only this namespace, e.g. mcp",
            "search|string|Only names containing this text",
            "include_vanilla|boolean|Also list the built-in minecraft: structures (many, default false)",
            "limit|integer|Max names (default 200, max 2000)"
         ),
         (s, a) -> {
            boolean vanilla = bool(a, "include_vanilla", false);
            String ns = str(a, "namespace");
            String search = str(a, "search");
            String q = search == null ? null : search.toLowerCase(Locale.ROOT);
            int limit = Math.max(1, Math.min(2000, intv(a, "limit", 200)));
            List<String> hits = s.getStructureTemplateManager()
               .listTemplates()
               .filter(id -> ns != null && !ns.isBlank() ? id.getNamespace().equals(ns) : vanilla || !id.getNamespace().equals("minecraft"))
               .map(Identifier::toString)
               .filter(n -> q == null || n.contains(q))
               .sorted()
               .toList();
            JsonObject o = new JsonObject();
            o.addProperty("total", hits.size());
            JsonArray arr = new JsonArray();
            hits.stream().limit(limit).forEach(arr::add);
            o.add("structures", arr);
            if (hits.size() > limit) {
               Map<String, Integer> perNs = new TreeMap<>();
               for (String n : hits) {
                  perNs.merge(n.substring(0, n.indexOf(':')), 1, Integer::sum);
               }
               JsonObject counts = new JsonObject();
               perNs.forEach(counts::addProperty);
               o.add("namespaces", counts);
            }
            return o;
         }
      );

      // ---------- containers and inventories ----------
      reg(
         "get_container",
         "Lists the contents of a container block (chest, barrel, furnace, hopper, shulker box, ...) with slot numbers.",
         schema("*x|integer|X", "*y|integer|Y", "*z|integer|Z", "dimension|string|Dimension (optional)"),
         (s, a) -> {
            ServerLevel l = level(s, a);
            BlockPos bp = pos(a);
            return Edits.loaded(l, bp, bp, () -> {
               Container c = containerAt(l, bp);
               JsonObject o = new JsonObject();
               o.addProperty("block", blockId(l.getBlockState(bp)));
               o.addProperty("slots", c.getContainerSize());
               o.add("items", itemsJson(c));
               return o;
            });
         }
      );
      reg(
         "set_inventory_slot",
         "Sets one slot of a container block (give x,y,z) or of a player's inventory (give player). count 0 or item minecraft:air empties the slot. Player slots: 0-8 hotbar, 9-35 main, 36-39 armor (feet to head), 40 offhand. Container edits are recorded for undo, player inventories are not. For items with enchantments/components use run_command 'item replace'.",
         schema(
            "player|string|Player whose inventory to edit",
            "x|integer|Container X",
            "y|integer|Container Y",
            "z|integer|Container Z",
            "*slot|integer|Slot number",
            "item|string|Item id, e.g. minecraft:bread (empty = clear slot)",
            "count|integer|Amount (default 1, capped at the max stack size; 0 clears)",
            "dimension|string|Dimension of the container (optional)"
         ),
         (s, a) -> {
            int slot = intv(a, "slot", -1);
            int count = intv(a, "count", 1);
            String itemStr = str(a, "item");
            ItemStack stack;
            if (itemStr == null || itemStr.isBlank() || count <= 0) {
               stack = ItemStack.EMPTY;
            } else {
               Identifier iid = Identifier.parse(itemStr.contains(":") ? itemStr : "minecraft:" + itemStr);
               Item item = BuiltInRegistries.ITEM.getOptional(iid).orElseThrow(() -> new IllegalArgumentException("Unknown item: " + itemStr));
               stack = new ItemStack(item, 1);
               stack.setCount(Math.min(count, stack.getMaxStackSize()));
            }
            String what = stack.isEmpty() ? "empty" : stack.getCount() + "x " + itemId(stack);

            String pn = str(a, "player");
            if (pn != null && !pn.isBlank()) {
               ServerPlayer p = player(s, playerName(a, "player"));
               if (slot < 0 || slot >= p.getInventory().getContainerSize()) {
                  throw new IllegalArgumentException("Slot must be 0-" + (p.getInventory().getContainerSize() - 1));
               }
               p.getInventory().setItem(slot, stack);
               p.getInventory().setChanged();
               return "Set slot " + slot + " of " + p.getName().getString() + " to " + what;
            }

            ServerLevel l = level(s, a);
            BlockPos bp = pos(a);
            return Edits.loaded(l, bp, bp, () -> {
               Container c = containerAt(l, bp);
               if (slot < 0 || slot >= c.getContainerSize()) {
                  throw new IllegalArgumentException("Slot must be 0-" + (c.getContainerSize() - 1));
               }
               return Edits.tracked(l, "set_inventory_slot " + slot + " at " + xyz(bp), List.of(bp), () -> {
                  c.setItem(slot, stack);
                  c.setChanged();
                  return "Set slot " + slot + " of " + blockId(l.getBlockState(bp)) + " at " + xyz(bp) + " to " + what;
               });
            });
         }
      );
   }

   public interface Handler {
      Object call(MinecraftServer var1, JsonObject var2) throws Exception;
   }

   public record Tool(String name, String desc, JsonObject schema, McpTools.Handler handler) {
      JsonObject toJson() {
         JsonObject o = new JsonObject();
         o.addProperty("name", this.name);
         o.addProperty("description", this.desc);
         o.add("inputSchema", this.schema);
         return o;
      }
   }
}
