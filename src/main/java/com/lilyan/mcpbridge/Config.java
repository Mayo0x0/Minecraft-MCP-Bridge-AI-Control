package com.lilyan.mcpbridge;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import net.fabricmc.loader.api.FabricLoader;

public final class Config {
   public static int port = 25876;
   public static String bind = "127.0.0.1";
   public static String token = "";
   public static boolean allowCommands = true;
   public static Set<String> blockedCommands = new LinkedHashSet<>(Set.of("stop", "op", "deop", "ban", "ban-ip", "pardon", "pardon-ip", "save-off"));
   public static boolean https = false;
   /** Extra host names / IPs the TLS certificate is valid for (localhost and 127.0.0.1 are always included). */
   public static Set<String> tlsNames = new LinkedHashSet<>();
   public static String tlsPassword = "";
   public static Path file;
   private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

   private Config() {
   }

   public static void load() {
      file = FabricLoader.getInstance().getConfigDir().resolve("mcpbridge.json");

      try {
         if (Files.exists(file)) {
            JsonObject o = (JsonObject)GSON.fromJson(Files.readString(file), JsonObject.class);
            if (o.has("port")) {
               port = o.get("port").getAsInt();
            }

            if (o.has("bind")) {
               bind = o.get("bind").getAsString();
            }

            if (o.has("token")) {
               token = o.get("token").getAsString();
            }

            if (o.has("allowCommands")) {
               allowCommands = o.get("allowCommands").getAsBoolean();
            }

            if (o.has("blockedCommands")) {
               blockedCommands = new LinkedHashSet<>();

               for (JsonElement e : o.getAsJsonArray("blockedCommands")) {
                  blockedCommands.add(e.getAsString().toLowerCase(Locale.ROOT));
               }
            }

            if (o.has("https")) {
               https = o.get("https").getAsBoolean();
            }

            if (o.has("tlsNames")) {
               tlsNames = new LinkedHashSet<>();

               for (JsonElement e : o.getAsJsonArray("tlsNames")) {
                  tlsNames.add(e.getAsString().trim());
               }
            }

            if (o.has("tlsPassword")) {
               tlsPassword = o.get("tlsPassword").getAsString();
            }
         }
      } catch (Exception e) {
         McpBridgeMod.LOG.warn("Unreadable config, using defaults: {}", e.toString());
      }

      if (token == null || token.length() < 16) {
         token = randomHex();
      }

      if (tlsPassword == null || tlsPassword.length() < 16) {
         tlsPassword = randomHex();
      }

      save();
   }

   private static String randomHex() {
      byte[] b = new byte[24];
      new SecureRandom().nextBytes(b);
      return HexFormat.of().formatHex(b);
   }

   public static String scheme() {
      return https ? "https" : "http";
   }

   public static void save() {
      try {
         JsonObject o = new JsonObject();
         o.addProperty("port", port);
         o.addProperty("bind", bind);
         o.addProperty("token", token);
         o.addProperty("allowCommands", allowCommands);
         JsonArray a = new JsonArray();
         blockedCommands.forEach(a::add);
         o.add("blockedCommands", a);
         o.addProperty("https", https);
         JsonArray n = new JsonArray();
         tlsNames.forEach(n::add);
         o.add("tlsNames", n);
         o.addProperty("tlsPassword", tlsPassword);
         Files.createDirectories(file.getParent());
         Files.writeString(file, GSON.toJson(o));
      } catch (Exception e) {
         McpBridgeMod.LOG.warn("Could not write the config: {}", e.toString());
      }
   }
}
