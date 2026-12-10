package com.lilyan.mcpbridge;

import com.google.gson.JsonObject;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Deque;
import java.util.concurrent.ConcurrentLinkedDeque;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityLevelChangeEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents.ServerStarted;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents.ServerStopping;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents.ChatMessage;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class McpBridgeMod implements ModInitializer {
   public static final Logger LOG = LoggerFactory.getLogger("mcpbridge");
   public static final Deque<String> CHAT = new ConcurrentLinkedDeque<>();
   public static volatile MinecraftServer SERVER;
   private static McpHttpServer http;
   public static Path scriptFile;

   public void onInitialize() {
      Config.load();
      extractScript();

      try {
         http = new McpHttpServer();
         http.start();
         LOG.info("MCP ready: {}://{}:{}/mcp", Config.scheme(), Config.bind, Config.port);
         LOG.info("To connect an AI (once): {}", connectCommand("claude-desktop"));
      } catch (Exception e) {
         LOG.error("Could not start the MCP server (port {} already in use, or HTTPS certificate problem?)", Config.port, e);
      }

      ServerLifecycleEvents.SERVER_STARTED.register((ServerStarted)server -> {
         SERVER = server;
         Events.clear(); // a new world starts with an empty log; ids keep counting so cursors stay valid
         LOG.info("World loaded: the AI can now act on it.");
      });
      net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents.END_SERVER_TICK.register(server -> Edits.releaseExpired(server, false));
      ServerLifecycleEvents.SERVER_STOPPING.register((ServerStopping)server -> {
         Edits.releaseExpired(server, true); // force-loads are saved with the world; never leave ours behind
         if (SERVER == server) {
            SERVER = null;
         }
      });
      ServerMessageEvents.CHAT_MESSAGE.register((ChatMessage)(msg, sender, params) -> {
         CHAT.addLast(sender.getName().getString() + ": " + msg.signedContent());

         while (CHAT.size() > 100) {
            CHAT.pollFirst();
         }
         JsonObject e = Events.at(sender.getName().getString(), sender.level(), sender.blockPosition());
         e.addProperty("message", msg.signedContent());
         Events.add("chat", e);
      });
      ServerPlayerEvents.JOIN.register((ServerPlayerEvents.Join)p -> Events.add("join", Events.at(p.getName().getString(), p.level(), p.blockPosition())));
      ServerPlayerEvents.LEAVE.register((ServerPlayerEvents.Leave)p -> Events.add("leave", Events.at(p.getName().getString(), p.level(), p.blockPosition())));
      ServerLivingEntityEvents.AFTER_DEATH.register((ServerLivingEntityEvents.AfterDeath)(entity, source) -> {
         // players and named mobs (pets) only, otherwise mob farms flood the log
         if (!(entity instanceof ServerPlayer) && !entity.hasCustomName()) {
            return;
         }
         JsonObject e = Events.at(entity instanceof ServerPlayer ? entity.getName().getString() : null, entity.level(), entity.blockPosition());
         if (!(entity instanceof ServerPlayer)) {
            e.addProperty("entity", entity.getName().getString());
            e.addProperty("entity_type", BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString());
         }
         e.addProperty("message", source.getLocalizedDeathMessage(entity).getString());
         if (source.getEntity() != null) {
            e.addProperty("killer", source.getEntity().getName().getString());
         }
         Events.add("death", e);
      });
      PlayerBlockBreakEvents.AFTER.register((PlayerBlockBreakEvents.After)(level, player, pos, state, be) -> {
         JsonObject e = Events.at(player.getName().getString(), level, pos);
         e.addProperty("block", BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString());
         Events.add("block_break", e);
      });
      ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL.register((ServerEntityLevelChangeEvents.AfterPlayerChange)(p, from, to) -> {
         JsonObject e = Events.at(p.getName().getString(), to, p.blockPosition());
         e.addProperty("from", from.dimension().identifier().toString());
         Events.add("dimension_change", e);
      });
      CommandRegistrationCallback.EVENT
         .register(
            (CommandRegistrationCallback)(dispatcher, registryAccess, environment) -> dispatcher.register(
               (LiteralArgumentBuilder)((LiteralArgumentBuilder)Commands.literal("mcp").requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS)))
                  .executes(
                     c -> {
                        String url = Config.scheme() + "://" + Config.bind + ":" + Config.port + "/mcp";
                        ((CommandSourceStack)c.getSource())
                           .sendSuccess(
                              () -> Component.literal(
                                 "MCP Bridge active: "
                                    + url
                                    + "\nTo connect an AI (once), run this command in PowerShell:\n"
                                    + connectCommand("claude-desktop")
                                    + "\n(replace claude-desktop with claude-code, codex, cursor, vscode, windsurf or gemini; without -Ai the script shows a menu)"
                              ),
                              false
                           );
                        return 1;
                     }
                  )
            )
         );
   }

   public static String connectCommand(String ai) {
      String gameDir = FabricLoader.getInstance().getGameDir().toAbsolutePath().normalize().toString();
      return "powershell -ExecutionPolicy Bypass -File \"" + scriptFile + "\" -Ai " + ai + " -GameDir \"" + gameDir + "\"";
   }

   private static void extractScript() {
      try {
         Path dir = FabricLoader.getInstance().getConfigDir().resolve("mcpbridge");
         Files.createDirectories(dir);
         scriptFile = dir.resolve("connect-ai.ps1");

         try (InputStream in = McpBridgeMod.class.getResourceAsStream("/assets/mcpbridge/connect-ai.ps1")) {
            if (in != null) {
               Files.copy(in, scriptFile, StandardCopyOption.REPLACE_EXISTING);
            }
         }
      } catch (Exception e) {
         LOG.warn("Could not copy the connection script: {}", e.toString());
         scriptFile = FabricLoader.getInstance().getConfigDir().resolve("mcpbridge").resolve("connect-ai.ps1");
      }
   }
}
