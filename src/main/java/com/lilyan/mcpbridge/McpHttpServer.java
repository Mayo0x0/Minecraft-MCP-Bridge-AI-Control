package com.lilyan.mcpbridge;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;

public final class McpHttpServer {
   private static final Gson GSON = new Gson();
   static final String VERSION = "1.3.0";
   private HttpServer http;

   public void start() throws Exception {
      InetSocketAddress addr = new InetSocketAddress(InetAddress.getByName(Config.bind), Config.port);
      if (Config.https) {
         HttpsServer s = HttpsServer.create(addr, 0);
         s.setHttpsConfigurator(new HttpsConfigurator(Tls.context(FabricLoader.getInstance().getConfigDir().resolve("mcpbridge"))));
         this.http = s;
      } else {
         this.http = HttpServer.create(addr, 0);
      }
      this.http.createContext("/mcp", this::handle);
      this.http.createContext("/", ex -> send(ex, 200, "text/plain; charset=utf-8", "Minecraft MCP Bridge OK. Endpoint: /mcp"));
      this.http.setExecutor(Executors.newCachedThreadPool(r -> {
         Thread t = new Thread(r, "mcpbridge-http");
         t.setDaemon(true);
         return t;
      }));
      this.http.start();
   }

   public void stop() {
      if (this.http != null) {
         this.http.stop(0);
      }
   }

   private boolean hostOk(HttpExchange ex) {
      if (!Config.bind.equals("127.0.0.1") && !Config.bind.equals("localhost")) {
         return true;
      }

      String h = ex.getRequestHeaders().getFirst("Host");
      if (h == null) {
         return true;
      }

      String n = h.toLowerCase(Locale.ROOT).trim();
      if (!n.startsWith("[")) {
         int i = n.lastIndexOf(58);
         if (i > 0) {
            n = n.substring(0, i);
         }
      } else {
         int i = n.indexOf(93);
         n = i > 0 ? n.substring(0, i + 1) : n;
      }

      return n.equals("127.0.0.1") || n.equals("localhost") || n.equals("[::1]");
   }

   private boolean authorized(HttpExchange ex) {
      String h = ex.getRequestHeaders().getFirst("Authorization");
      String got = null;
      if (h != null && h.regionMatches(true, 0, "Bearer ", 0, 7)) {
         got = h.substring(7).trim();
      }

      if (got == null) {
         String q = ex.getRequestURI().getRawQuery();
         if (q != null) {
            for (String p : q.split("&")) {
               if (p.startsWith("token=")) {
                  got = p.substring(6);
               }
            }
         }
      }

      return got != null && MessageDigest.isEqual(got.getBytes(StandardCharsets.UTF_8), Config.token.getBytes(StandardCharsets.UTF_8));
   }

   private void handle(HttpExchange ex) throws IOException {
      try {
         String m = ex.getRequestMethod();
         if (!this.hostOk(ex)) {
            send(ex, 403, "text/plain; charset=utf-8", "Forbidden host");
            return;
         }

         if (!this.authorized(ex)) {
            ex.getResponseHeaders().add("WWW-Authenticate", "Bearer");
            send(ex, 401, "text/plain; charset=utf-8", "Unauthorized");
            return;
         }

         if (m.equals("DELETE")) {
            send(ex, 200, null, "");
            return;
         }

         if (!m.equals("POST")) {
            ex.getResponseHeaders().add("Allow", "POST");
            send(ex, 405, "text/plain; charset=utf-8", "Use POST");
            return;
         }

         String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
         JsonElement in = (JsonElement)GSON.fromJson(body, JsonElement.class);
         JsonElement out;
         if (in != null && in.isJsonArray()) {
            JsonArray arr = new JsonArray();

            for (JsonElement e : in.getAsJsonArray()) {
               JsonObject r = this.process(e.getAsJsonObject());
               if (r != null) {
                  arr.add(r);
               }
            }

            out = arr.isEmpty() ? null : arr;
         } else if (in != null && in.isJsonObject()) {
            out = this.process(in.getAsJsonObject());
         } else {
            out = error(null, -32700, "Parse error");
         }

         if (out == null) {
            send(ex, 202, null, "");
         } else {
            send(ex, 200, "application/json; charset=utf-8", GSON.toJson(out));
         }
      } catch (Throwable t) {
         McpBridgeMod.LOG.warn("MCP HTTP error", t);
         send(ex, 500, "text/plain; charset=utf-8", "Internal error");
      }
   }

   private JsonObject process(JsonObject req) {
      JsonElement id = req.get("id");
      String method = req.has("method") ? req.get("method").getAsString() : "";
      if (id == null) {
         return null;
      }

      try {
         switch (method) {
            case "initialize": {
               JsonObject res = new JsonObject();
               String pv = "2025-03-26";
               if (req.has("params") && req.getAsJsonObject("params").has("protocolVersion")) {
                  pv = req.getAsJsonObject("params").get("protocolVersion").getAsString();
               }

               res.addProperty("protocolVersion", pv);
               JsonObject caps = new JsonObject();
               caps.add("tools", new JsonObject());
               res.add("capabilities", caps);
               JsonObject info = new JsonObject();
               info.addProperty("name", "minecraft-mcp-bridge");
               info.addProperty("version", VERSION);
               res.add("serverInfo", info);
               res.addProperty(
                  "instructions",
                  "You control a Minecraft Java world (version: see get_server_status). Use get_server_status/list_players to look around, get_heightmap and read_region to see terrain and builds, then the action tools. get_events tells you what happened in the game since your last call (pass the returned 'next' as 'since'). Chunks are loaded automatically when needed. Block edits via set_block, fill_blocks, place_blocks, place_structure and container slots can be reverted with undo; run_command changes cannot. run_command runs any Minecraft command (without the /). list_registry shows which blocks, items, entities, mods and commands exist, including modded ones. If the Just Enough Backups mod is installed, list_backups and restore_area put back a damaged area from a backup without touching the rest of the world (dry_run first)."
                     + RegistryInfo.instructionsHint()
               );
               return result(id, res);
            }
            case "ping":
               return result(id, new JsonObject());
            case "tools/list": {
               JsonObject res = new JsonObject();
               JsonArray tools = new JsonArray();
               McpTools.TOOLS.values().forEach(t -> tools.add(t.toJson()));
               res.add("tools", tools);
               return result(id, res);
            }
            case "tools/call":
               return result(id, this.callTool(req.getAsJsonObject("params")));
            default:
               return error(id, -32601, "Method not found: " + method);
         }
      } catch (Exception e) {
         return error(id, -32603, String.valueOf(e));
      }
   }

   private JsonObject callTool(JsonObject params) {
      String name = params.get("name").getAsString();
      JsonObject args = params.has("arguments") && params.get("arguments").isJsonObject() ? params.getAsJsonObject("arguments") : new JsonObject();
      McpTools.Tool tool = McpTools.TOOLS.get(name);
      boolean isError = false;
      MinecraftServer mc = McpBridgeMod.SERVER;
      String text;
      if (tool == null) {
         text = "Unknown tool: " + name;
         isError = true;
      } else if (mc == null) {
         text = "No Minecraft world is loaded on this side. Open a singleplayer world, or connect to the MCP of the server you play on, then try again.";
         isError = true;
      } else {
         CompletableFuture<Object> f = new CompletableFuture<>();
         mc.execute(() -> {
            try {
               f.complete(tool.handler().call(mc, args));
            } catch (Throwable t) {
               f.completeExceptionally(t);
            }
         });

         try {
            // generous: loading/generating chunks for large edits can take a while
            Object o = f.get(60L, TimeUnit.SECONDS);
            text = o instanceof JsonElement je ? GSON.toJson(je) : String.valueOf(o);
         } catch (ExecutionException e) {
            Throwable c = e.getCause() != null ? e.getCause() : e;
            text = "Error: " + c.getMessage();
            isError = true;
         } catch (TimeoutException | InterruptedException e) {
            text = "Error: timed out waiting for the Minecraft server thread";
            isError = true;
         }
      }

      JsonObject res = new JsonObject();
      JsonArray content = new JsonArray();
      JsonObject c = new JsonObject();
      c.addProperty("type", "text");
      c.addProperty("text", text);
      content.add(c);
      res.add("content", content);
      res.addProperty("isError", isError);
      return res;
   }

   private static JsonObject result(JsonElement id, JsonObject res) {
      JsonObject o = new JsonObject();
      o.addProperty("jsonrpc", "2.0");
      o.add("id", id);
      o.add("result", res);
      return o;
   }

   private static JsonObject error(JsonElement id, int code, String msg) {
      JsonObject o = new JsonObject();
      o.addProperty("jsonrpc", "2.0");
      o.add("id", (JsonElement)(id == null ? JsonNull.INSTANCE : id));
      JsonObject e = new JsonObject();
      e.addProperty("code", code);
      e.addProperty("message", msg);
      o.add("error", e);
      return o;
   }

   private static void send(HttpExchange ex, int code, String type, String body) throws IOException {
      byte[] b = body.getBytes(StandardCharsets.UTF_8);
      if (type != null) {
         ex.getResponseHeaders().set("Content-Type", type);
      }

      if (b.length == 0) {
         ex.sendResponseHeaders(code, -1L);
      } else {
         ex.sendResponseHeaders(code, b.length);
         ex.getResponseBody().write(b);
      }

      ex.close();
   }
}
