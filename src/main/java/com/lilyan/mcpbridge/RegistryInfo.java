package com.lilyan.mcpbridge;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.tree.CommandNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.metadata.ModMetadata;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.properties.Property;

/** What exists in this game: registries (blocks, items, ... including modded ones), installed mods, commands. */
final class RegistryInfo {
   private RegistryInfo() {
   }

   /** Namespace -> [blocks, items, entities] for every namespace except minecraft. */
   static Map<String, int[]> contentCounts() {
      Map<String, int[]> m = new TreeMap<>();
      count(m, BuiltInRegistries.BLOCK, 0);
      count(m, BuiltInRegistries.ITEM, 1);
      count(m, BuiltInRegistries.ENTITY_TYPE, 2);
      return m;
   }

   private static void count(Map<String, int[]> m, Registry<?> r, int slot) {
      for (Identifier id : r.keySet()) {
         if (!id.getNamespace().equals("minecraft")) {
            m.computeIfAbsent(id.getNamespace(), k -> new int[3])[slot]++;
         }
      }
   }

   private static JsonObject mod(String id, int[] counts) {
      JsonObject o = new JsonObject();
      o.addProperty("id", id);
      FabricLoader.getInstance().getModContainer(id).map(ModContainer::getMetadata).ifPresent(md -> {
         o.addProperty("name", md.getName());
         o.addProperty("version", md.getVersion().getFriendlyString());
         if (!md.getDescription().isBlank()) {
            o.addProperty("description", md.getDescription());
         }
      });
      if (counts != null) {
         o.addProperty("blocks", counts[0]);
         o.addProperty("items", counts[1]);
         o.addProperty("entities", counts[2]);
      }
      return o;
   }

   /** One line per content mod for the MCP instructions, so the AI knows about modded blocks without asking. */
   static String instructionsHint() {
      Map<String, int[]> c = contentCounts();
      if (c.isEmpty()) {
         return "";
      }
      StringBuilder sb = new StringBuilder(" Mods adding content to this game:");
      int n = 0;
      for (Map.Entry<String, int[]> e : c.entrySet()) {
         if (n++ == 25) {
            sb.append(" ... (").append(c.size() - 25).append(" more, see list_registry registry=mods);");
            break;
         }
         JsonObject m = mod(e.getKey(), e.getValue());
         sb.append(' ').append(m.has("name") ? m.get("name").getAsString() : e.getKey()).append(" [namespace ").append(e.getKey()).append(", ")
            .append(e.getValue()[0]).append(" blocks, ").append(e.getValue()[1]).append(" items]");
         if (m.has("description")) {
            String d = m.get("description").getAsString().replaceAll("\\s+", " ");
            sb.append(": ").append(d.length() > 140 ? d.substring(0, 137) + "..." : d);
         }
         sb.append(';');
      }
      sb.append(" When a task fits what a mod offers (roads, signs, furniture, machines, decoration ...), prefer its blocks:"
         + " find them with list_registry (registry=block, namespace=<namespace> or search=<word>) before building.");
      return sb.toString();
   }

   static JsonObject list(MinecraftServer s, String registry, String namespace, String search, int offset, int limit, boolean all) {
      String reg = registry.toLowerCase(Locale.ROOT).trim();
      List<String> words = new ArrayList<>();
      if (search != null) {
         for (String w : search.toLowerCase(Locale.ROOT).split("[\\s_]+")) {
            if (!w.isBlank()) {
               words.add(w);
            }
         }
      }
      JsonArray entries = new JsonArray();
      int total = 0;

      switch (reg) {
         case "mods": {
            Map<String, int[]> c = contentCounts();
            for (ModContainer mc : FabricLoader.getInstance().getAllMods()) {
               ModMetadata md = mc.getMetadata();
               String id = md.getId();
               // library modules hidden unless all=true: fabric API parts, loader, java, minecraft
               boolean lib = id.equals("java") || id.equals("minecraft") || id.equals("fabricloader") || id.startsWith("fabric-") && !id.equals("fabric-api") || mc.getContainingMod().isPresent();
               if (lib && !all && !c.containsKey(id) || !matches(words, id + " " + md.getName() + " " + md.getDescription())) {
                  continue;
               }
               if (total++ >= offset && entries.size() < limit) {
                  entries.add(mod(id, c.get(id)));
               }
            }
            break;
         }
         case "commands": {
            CommandDispatcher<CommandSourceStack> d = s.getCommands().getDispatcher();
            CommandSourceStack src = s.createCommandSourceStack();
            List<CommandNode<CommandSourceStack>> hits = new ArrayList<>();
            for (CommandNode<CommandSourceStack> node : d.getRoot().getChildren()) {
               if (matches(words, node.getName())) {
                  hits.add(node);
               }
            }
            hits.sort((x, y) -> x.getName().compareTo(y.getName()));
            total = hits.size();
            boolean usage = total <= 10; // syntax only for a narrowed search, it gets long
            for (CommandNode<CommandSourceStack> node : hits.subList(Math.min(offset, total), Math.min(total, offset + limit))) {
               if (!usage) {
                  entries.add(node.getName());
                  continue;
               }
               JsonObject o = new JsonObject();
               o.addProperty("command", node.getName());
               JsonArray u = new JsonArray();
               for (String line : d.getSmartUsage(node, src).values()) {
                  u.add(node.getName() + " " + line);
               }
               o.add("usage", u);
               entries.add(o);
            }
            break;
         }
         case "registries": {
            List<String> ids = new ArrayList<>();
            s.registryAccess().registries().forEach(e -> ids.add(e.key().identifier().toString()));
            ids.sort(null);
            for (String id : ids) {
               if (matches(words, id) && total++ >= offset && entries.size() < limit) {
                  entries.add(id);
               }
            }
            break;
         }
         default: {
            if (reg.equals("entity")) {
               reg = "entity_type";
            }
            Identifier rid = Identifier.tryParse(reg);
            Registry<Object> r = rid == null ? null : s.registryAccess().lookup(ResourceKey.<Object>createRegistryKey(rid)).orElse(null);
            if (r == null) {
               throw new IllegalArgumentException("Unknown registry: " + registry + " (try block, item, entity_type, enchantment, worldgen/biome, mods, commands or registries)");
            }
            List<Identifier> ids = new ArrayList<>(r.keySet());
            ids.sort(null);
            List<Object[]> hits = new ArrayList<>();
            for (Identifier id : ids) {
               if (namespace != null && !id.getNamespace().equals(namespace)) {
                  continue;
               }
               Object v = r.getValue(id);
               String name = displayName(v);
               if (matches(words, id.toString() + " " + (name == null ? "" : name))) {
                  hits.add(new Object[]{id, v, name});
               }
            }
            total = hits.size();
            boolean props = total <= 30; // block state options only for a narrowed search
            for (Object[] h : hits.subList(Math.min(offset, total), Math.min(total, offset + limit))) {
               Object v = h[1];
               if (h[2] == null && !(v instanceof Block)) {
                  entries.add(h[0].toString());
                  continue;
               }
               JsonObject o = new JsonObject();
               o.addProperty("id", h[0].toString());
               if (h[2] != null) {
                  o.addProperty("name", (String)h[2]);
               }
               if (props && v instanceof Block b && !b.getStateDefinition().getProperties().isEmpty()) {
                  JsonObject p = new JsonObject();
                  for (Property<?> prop : b.getStateDefinition().getProperties()) {
                     p.add(prop.getName(), values(prop));
                  }
                  o.add("properties", p);
               }
               entries.add(o);
            }
            reg = rid.toString();
         }
      }

      JsonObject out = new JsonObject();
      out.addProperty("registry", reg);
      out.addProperty("total", total);
      out.addProperty("offset", offset);
      if (offset + entries.size() < total) {
         out.addProperty("next_offset", offset + entries.size());
      }
      out.add("entries", entries);
      return out;
   }

   private static boolean matches(List<String> words, String text) {
      String t = text.toLowerCase(Locale.ROOT).replace('_', ' ');
      for (String w : words) {
         if (!t.contains(w)) {
            return false;
         }
      }
      return true;
   }

   private static <T extends Comparable<T>> JsonArray values(Property<T> p) {
      JsonArray a = new JsonArray();
      for (T v : p.getPossibleValues()) {
         a.add(p.getName(v));
      }
      return a;
   }

   /** English display name for blocks, items and entities; null when there is none or only an untranslated key. */
   private static String displayName(Object v) {
      String n;
      if (v instanceof Block b) {
         n = b.getName().getString();
      } else if (v instanceof Item i) {
         n = new ItemStack(i).getHoverName().getString();
      } else if (v instanceof EntityType<?> e) {
         n = e.getDescription().getString();
      } else {
         return null;
      }
      // server without the mod's language file shows the raw key, e.g. block.roads.sign_stop
      return n.isBlank() || n.matches("[a-z0-9_]+(\\.[a-z0-9_/]+)+") ? null : n;
   }
}
