package com.lilyan.mcpbridge;

import com.google.gson.JsonObject;
import java.util.Set;

/** Self-check for the Events cursor logic (no Minecraft needed). Run with the mod classes on the classpath. */
public class EventsSelfTest {
   public static void main(String[] a) {
      for (int i = 0; i < 5; i++) {
         Events.add(i % 2 == 0 ? "chat" : "join", new JsonObject());
      }
      JsonObject r = Events.since(0, Set.of(), 100);
      check(r.getAsJsonArray("events").size() == 5 && r.get("next").getAsLong() == 5 && !r.has("missed"), "all events, next=5");

      r = Events.since(0, Set.of(), 2);
      check(r.getAsJsonArray("events").size() == 2 && r.get("next").getAsLong() == 2 && r.get("more").getAsBoolean(), "limit pages with more=true");

      r = Events.since(0, Set.of("join"), 100);
      check(r.getAsJsonArray("events").size() == 2 && r.get("next").getAsLong() == 5, "type filter, cursor skips filtered events");

      r = Events.since(5, Set.of(), 100);
      check(r.getAsJsonArray("events").isEmpty() && r.get("next").getAsLong() == 5, "nothing new keeps cursor");

      for (int i = 0; i < Events.MAX + 10; i++) {
         Events.add("chat", new JsonObject());
      }
      r = Events.since(5, Set.of(), 1);
      check(r.get("missed").getAsLong() == 10, "overflow reports missed events: " + r.get("missed"));

      Events.clear();
      Events.add("chat", new JsonObject());
      r = Events.since(0, Set.of(), 100);
      check(r.getAsJsonArray("events").get(0).getAsJsonObject().get("id").getAsLong() == Events.MAX + 16, "ids keep counting after clear");
      System.out.println("ALL EVENT CHECKS PASSED");
   }

   static void check(boolean ok, String what) {
      if (!ok) {
         throw new AssertionError("FAILED: " + what);
      }
      System.out.println("ok   " + what);
   }
}
