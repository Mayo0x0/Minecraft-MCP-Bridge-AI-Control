package com.lilyan.mcpbridge;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.BlockPos.MutableBlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;

public final class McpTools {
   public static final Map<String, McpTools.Tool> TOOLS = new LinkedHashMap<>();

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
         throw new IllegalArgumentException("Paramètre manquant : " + k);
      } else if (v.indexOf(10) < 0 && v.indexOf(13) < 0) {
         return v;
      } else {
         throw new IllegalArgumentException("Retour à la ligne interdit dans : " + k);
      }
   }

   private static double num(JsonObject a, String k) {
      if (a.has(k) && !a.get(k).isJsonNull()) {
         return a.get(k).getAsDouble();
      } else {
         throw new IllegalArgumentException("Paramètre manquant : " + k);
      }
   }

   private static int intv(JsonObject a, String k, int def) {
      return a.has(k) && !a.get(k).isJsonNull() ? a.get(k).getAsInt() : def;
   }

   private static String f(double d) {
      return String.format(Locale.ROOT, "%.2f", d);
   }

   private static String playerName(JsonObject a, String k) {
      String n = req(a, k);
      if (!n.matches("[A-Za-z0-9_.]{1,32}")) {
         throw new IllegalArgumentException("Nom de joueur invalide : " + n);
      } else {
         return n;
      }
   }

   private static ServerPlayer player(MinecraftServer s, String name) {
      ServerPlayer p = s.getPlayerList().getPlayerByName(name);
      if (p == null) {
         throw new IllegalArgumentException("Joueur introuvable (hors ligne ?) : " + name);
      } else {
         return p;
      }
   }

   private static String in(JsonObject a) {
      String d = str(a, "dimension");
      if (d == null || d.isBlank()) {
         return "";
      } else if (!d.matches("[a-z0-9_:./-]+")) {
         throw new IllegalArgumentException("Dimension invalide : " + d);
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

         throw new IllegalArgumentException("Dimension inconnue : " + d);
      } else {
         return s.overworld();
      }
   }

   private static String itemId(ItemStack st) {
      return BuiltInRegistries.ITEM.getKey(st.getItem()).toString();
   }

   static String run(MinecraftServer s, String cmd, String asPlayer, boolean checkBlock) {
      String c = cmd.trim();
      if (c.startsWith("/")) {
         c = c.substring(1);
      }

      if (c.isEmpty()) {
         throw new IllegalArgumentException("Commande vide");
      }

      if (checkBlock) {
         if (!Config.allowCommands) {
            throw new IllegalStateException("run_command est désactivé (allowCommands=false dans la config)");
         }

         String first = c.split("\\s+")[0].toLowerCase(Locale.ROOT);
         if (Config.blockedCommands.contains(first)) {
            throw new IllegalStateException("Commande bloquée par la config : " + first);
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
      return out.isEmpty() ? "(commande exécutée, aucune sortie)" : String.join("\n", out);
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
         JsonArray inv = new JsonArray();

         for (int i = 0; i < p.getInventory().getContainerSize(); i++) {
            ItemStack st = p.getInventory().getItem(i);
            if (!st.isEmpty()) {
               JsonObject e = new JsonObject();
               e.addProperty("slot", i);
               e.addProperty("item", itemId(st));
               e.addProperty("count", st.getCount());
               inv.add(e);
            }
         }

         o.add("inventory", inv);
      }

      return o;
   }

   static {
      reg(
         "get_server_status",
         "État du serveur Minecraft : version, joueurs en ligne, performances (ms par tick), dimensions, météo, heure.",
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
            return o;
         }
      );
      reg("list_players", "Liste les joueurs connectés avec position, dimension et vie.", schema(), (s, a) -> {
         JsonArray arr = new JsonArray();

         for (ServerPlayer p : s.getPlayerList().getPlayers()) {
            arr.add(playerJson(p, false));
         }

         return arr;
      });
      reg(
         "get_player_info",
         "Infos détaillées d'un joueur (position, vie, faim, mode de jeu, inventaire complet).",
         schema("*player|string|Nom du joueur"),
         (s, a) -> playerJson(player(s, playerName(a, "player")), true)
      );
      reg(
         "run_command",
         "Exécute n'importe quelle commande Minecraft (sans le /) avec les droits maximum et renvoie le résultat. Ex: 'time set day', 'summon minecraft:creeper 0 70 0', 'effect give Steve speed 60 2'. as_player = exécuter en tant que ce joueur (pour ~ ~ ~ et @s). Sans as_player, utilise des coordonnées explicites.",
         schema("*command|string|La commande, sans le /", "as_player|string|Nom du joueur qui exécute (optionnel)"),
         (s, a) -> run(s, req(a, "command"), str(a, "as_player"), true)
      );
      reg(
         "send_chat",
         "Envoie un message dans le chat (à tous, ou à un seul joueur).",
         schema("*message|string|Le message", "player|string|Destinataire (sinon tout le monde)"),
         (s, a) -> {
            Component c = Component.literal("[IA] " + req(a, "message"));
            String to = str(a, "player");
            if (to != null && !to.isBlank()) {
               player(s, to).sendSystemMessage(c);
            } else {
               s.getPlayerList().broadcastSystemMessage(c, false);
            }

            return "Message envoyé";
         }
      );
      reg(
         "get_recent_chat",
         "Derniers messages écrits par les joueurs dans le chat (pour réagir à ce qu'ils disent).",
         schema("limit|integer|Nombre de messages (défaut 20, max 100)"),
         (s, a) -> {
            int n = Math.max(1, Math.min(100, intv(a, "limit", 20)));
            List<String> all = new ArrayList<>(McpBridgeMod.CHAT);
            List<String> sub = all.subList(Math.max(0, all.size() - n), all.size());
            return sub.isEmpty() ? "(aucun message)" : String.join("\n", sub);
         }
      );
      reg(
         "teleport_player",
         "Téléporte un joueur à des coordonnées (dimension optionnelle : overworld, the_nether, the_end).",
         schema("*player|string|Joueur", "*x|number|X", "*y|number|Y", "*z|number|Z", "dimension|string|Dimension (optionnel)"),
         (s, a) -> cmd(s, in(a) + "tp " + playerName(a, "player") + " " + f(num(a, "x")) + " " + f(num(a, "y")) + " " + f(num(a, "z")))
      );
      reg(
         "give_item",
         "Donne un objet à un joueur.",
         schema("*player|string|Joueur", "*item|string|Id de l'objet, ex: minecraft:diamond_sword", "count|integer|Quantité (défaut 1)"),
         (s, a) -> cmd(s, "give " + playerName(a, "player") + " " + req(a, "item") + " " + Math.max(1, intv(a, "count", 1)))
      );
      reg(
         "set_gamemode",
         "Change le mode de jeu d'un joueur.",
         schema("*player|string|Joueur", "*mode|string|survival, creative, adventure ou spectator"),
         (s, a) -> {
            String m = req(a, "mode").toLowerCase(Locale.ROOT);
            if (!List.of("survival", "creative", "adventure", "spectator").contains(m)) {
               throw new IllegalArgumentException("Mode invalide : " + m);
            } else {
               return cmd(s, "gamemode " + m + " " + playerName(a, "player"));
            }
         }
      );
      reg(
         "set_time",
         "Change l'heure : day, noon, night, midnight ou un nombre de ticks.",
         schema("*time|string|day, noon, night, midnight ou ticks"),
         (s, a) -> {
            String tx = req(a, "time");
            if (!tx.matches("[a-z0-9]+")) {
               throw new IllegalArgumentException("Heure invalide");
            } else {
               return cmd(s, "time set " + tx);
            }
         }
      );
      reg("set_weather", "Change la météo.", schema("*weather|string|clear, rain ou thunder", "duration|integer|Durée en secondes (optionnel)"), (s, a) -> {
         String w = req(a, "weather").toLowerCase(Locale.ROOT);
         if (!List.of("clear", "rain", "thunder").contains(w)) {
            throw new IllegalArgumentException("Météo invalide : " + w);
         }

         int d = intv(a, "duration", 0);
         return cmd(s, "weather " + w + (d > 0 ? " " + d : ""));
      });
      reg(
         "get_block",
         "Lit le bloc à une position.",
         schema("*x|integer|X", "*y|integer|Y", "*z|integer|Z", "dimension|string|Dimension (optionnel)"),
         (s, a) -> {
            ServerLevel l = level(s, a);
            BlockPos bp = new BlockPos((int)num(a, "x"), (int)num(a, "y"), (int)num(a, "z"));
            return !l.hasChunkAt(bp) ? "Chunk non chargé à cet endroit" : BuiltInRegistries.BLOCK.getKey(l.getBlockState(bp).getBlock()).toString();
         }
      );
      reg(
         "set_block",
         "Place un bloc (ex: minecraft:diamond_block ou minecraft:oak_stairs[facing=north]).",
         schema("*x|integer|X", "*y|integer|Y", "*z|integer|Z", "*block|string|Bloc", "dimension|string|Dimension (optionnel)"),
         (s, a) -> cmd(s, in(a) + "setblock " + (int)num(a, "x") + " " + (int)num(a, "y") + " " + (int)num(a, "z") + " " + req(a, "block"))
      );
      reg(
         "fill_blocks",
         "Remplit un cuboïde de blocs (max 32768 blocs). Utilise 'minecraft:air' pour creuser.",
         schema(
            "*x1|integer|X1",
            "*y1|integer|Y1",
            "*z1|integer|Z1",
            "*x2|integer|X2",
            "*y2|integer|Y2",
            "*z2|integer|Z2",
            "*block|string|Bloc",
            "mode|string|replace (défaut), hollow, outline, destroy, keep",
            "dimension|string|Dimension (optionnel)"
         ),
         (s, a) -> {
            String mode = str(a, "mode");
            if (mode != null && !List.of("replace", "hollow", "outline", "destroy", "keep").contains(mode)) {
               throw new IllegalArgumentException("Mode invalide : " + mode);
            } else {
               return cmd(
                  s,
                  in(a)
                     + "fill "
                     + (int)num(a, "x1")
                     + " "
                     + (int)num(a, "y1")
                     + " "
                     + (int)num(a, "z1")
                     + " "
                     + (int)num(a, "x2")
                     + " "
                     + (int)num(a, "y2")
                     + " "
                     + (int)num(a, "z2")
                     + " "
                     + req(a, "block")
                     + (mode != null ? " " + mode : "")
               );
            }
         }
      );
      JsonObject pb = schema("*blocks|array|Liste de {x,y,z,block} (max 1000)", "dimension|string|Dimension (optionnel)");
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
         "Place plusieurs blocs d'un coup (pour construire des structures). Max 1000 blocs.",
         pb,
         (s, a) -> {
            JsonArray arr = a.getAsJsonArray("blocks");
            if (arr != null && arr.size() <= 1000) {
               String prefix = in(a);
               int ok = 0;
               int fail = 0;

               for (JsonElement e : arr) {
                  JsonObject b = e.getAsJsonObject();
                  String r = cmd(s, prefix + "setblock " + (int)num(b, "x") + " " + (int)num(b, "y") + " " + (int)num(b, "z") + " " + req(b, "block"));
                  if (!r.toLowerCase(Locale.ROOT).contains("could not")
                     && !r.toLowerCase(Locale.ROOT).contains("unknown")
                     && !r.toLowerCase(Locale.ROOT).contains("expected")) {
                     ok++;
                  } else {
                     fail++;
                  }
               }

               return ok + " blocs placés (ou inchangés), " + fail + " échecs";
            } else {
               throw new IllegalArgumentException("blocks manquant ou > 1000");
            }
         }
      );
      reg(
         "scan_area",
         "Compte les blocs (hors air) autour d'un point, rayon max 10. Utile pour 'voir' le terrain.",
         schema(
            "*x|integer|Centre X",
            "*y|integer|Centre Y",
            "*z|integer|Centre Z",
            "radius|integer|Rayon (défaut 5, max 10)",
            "dimension|string|Dimension (optionnel)"
         ),
         (s, a) -> {
            ServerLevel l = level(s, a);
            int r = Math.max(1, Math.min(10, intv(a, "radius", 5)));
            int cx = (int)num(a, "x");
            int cy = (int)num(a, "y");
            int cz = (int)num(a, "z");
            Map<String, Integer> counts = new TreeMap<>();
            int unloaded = 0;
            MutableBlockPos m = new MutableBlockPos();

            for (int dx = -r; dx <= r; dx++) {
               for (int dy = -r; dy <= r; dy++) {
                  for (int dz = -r; dz <= r; dz++) {
                     m.set(cx + dx, cy + dy, cz + dz);
                     if (!l.hasChunkAt(m)) {
                        unloaded++;
                     } else {
                        BlockState st = l.getBlockState(m);
                        if (!st.isAir()) {
                           counts.merge(BuiltInRegistries.BLOCK.getKey(st.getBlock()).toString(), 1, Integer::sum);
                        }
                     }
                  }
               }
            }

            JsonObject o = new JsonObject();
            JsonObject c = new JsonObject();
            counts.forEach(c::addProperty);
            o.add("blocks", c);
            o.addProperty("unloaded_positions", unloaded);
            return o;
         }
      );
      reg(
         "nearby_entities",
         "Liste les entités (mobs, objets, joueurs...) autour d'un joueur ou d'un point. Rayon max 64.",
         schema(
            "player|string|Centre = ce joueur",
            "x|number|Centre X (si pas de joueur)",
            "y|number|Centre Y",
            "z|number|Centre Z",
            "radius|number|Rayon (défaut 16, max 64)",
            "dimension|string|Dimension (si coordonnées)"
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
            List<Entity> list = l.getEntities((Entity)null, box, ex -> true);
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
         "Fait apparaître une entité (ex: minecraft:zombie).",
         schema("*entity|string|Id de l'entité", "*x|number|X", "*y|number|Y", "*z|number|Z", "dimension|string|Dimension (optionnel)"),
         (s, a) -> cmd(s, in(a) + "summon " + req(a, "entity") + " " + f(num(a, "x")) + " " + f(num(a, "y")) + " " + f(num(a, "z")))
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
