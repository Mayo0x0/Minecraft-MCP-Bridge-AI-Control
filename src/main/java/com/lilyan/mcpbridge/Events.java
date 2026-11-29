package com.lilyan.mcpbridge;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayDeque;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;

/** In-memory event log; the AI reads it with get_events(since=cursor) instead of polling the world. */
final class Events {
   static final int MAX = 1000;
   private static final ArrayDeque<JsonObject> LOG = new ArrayDeque<>();
   private static long nextId = 1;

   private Events() {
   }

   static synchronized void add(String type, JsonObject data) {
      data.addProperty("id", nextId++);
      data.addProperty("type", type);
      data.addProperty("time", System.currentTimeMillis());
      LOG.addLast(data);
      while (LOG.size() > MAX) {
         LOG.pollFirst();
      }
   }

   static JsonObject at(String player, Level level, BlockPos pos) {
      JsonObject o = new JsonObject();
      if (player != null) {
         o.addProperty("player", player);
      }
      o.addProperty("dimension", level.dimension().identifier().toString());
      o.addProperty("x", pos.getX());
      o.addProperty("y", pos.getY());
      o.addProperty("z", pos.getZ());
      return o;
   }

   /** Events with id > since, oldest first, optionally only the given types. */
   static synchronized JsonObject since(long since, Set<String> types, int limit) {
      JsonArray out = new JsonArray();
      long last = since;
      boolean more = false;
      for (JsonObject e : LOG) {
         long id = e.get("id").getAsLong();
         if (id <= since) {
            continue;
         }
         if (out.size() >= limit) {
            more = true;
            break;
         }
         last = id; // cursor also skips filtered-out events
         if (types.isEmpty() || types.contains(e.get("type").getAsString())) {
            out.add(e);
         }
      }
      if (!more && nextId - 1 > last) {
         last = nextId - 1;
      }
      JsonObject r = new JsonObject();
      r.addProperty("next", last);
      r.addProperty("more", more);
      long first = LOG.isEmpty() ? nextId : LOG.peekFirst().get("id").getAsLong();
      if (since + 1 < first && since < nextId - 1) {
         r.addProperty("missed", first - since - 1); // older than the buffer keeps
      }
      r.add("events", out);
      return r;
   }

   static synchronized void clear() {
      LOG.clear();
   }
}
