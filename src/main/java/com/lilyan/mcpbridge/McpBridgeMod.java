package com.lilyan.mcpbridge;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Deque;
import java.util.concurrent.ConcurrentLinkedDeque;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents.ServerStarted;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents.ServerStopping;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents.ChatMessage;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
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
         LOG.info("World loaded: the AI can now act on it.");
      });
      ServerLifecycleEvents.SERVER_STOPPING.register((ServerStopping)server -> {
         if (SERVER == server) {
            SERVER = null;
         }
      });
      ServerMessageEvents.CHAT_MESSAGE.register((ChatMessage)(msg, sender, params) -> {
         CHAT.addLast(sender.getName().getString() + ": " + msg.signedContent());

         while (CHAT.size() > 100) {
            CHAT.pollFirst();
         }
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
