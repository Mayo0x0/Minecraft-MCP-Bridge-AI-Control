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
         LOG.info("MCP prêt : http://{}:{}/mcp", Config.bind, Config.port);
         LOG.info("Pour connecter une IA (une seule fois) : {}", connectCommand("claude-desktop"));
      } catch (Exception e) {
         LOG.error("Impossible de démarrer le serveur MCP (port {} déjà utilisé ?)", Config.port, e);
      }

      ServerLifecycleEvents.SERVER_STARTED.register((ServerStarted)server -> {
         SERVER = server;
         LOG.info("Monde chargé : l'IA peut maintenant agir dessus.");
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
                        String url = "http://" + Config.bind + ":" + Config.port + "/mcp";
                        ((CommandSourceStack)c.getSource())
                           .sendSuccess(
                              () -> Component.literal(
                                 "MCP Bridge actif : "
                                    + url
                                    + "\nPour connecter une IA (1 seule fois), copie cette commande dans PowerShell :\n"
                                    + connectCommand("claude-desktop")
                                    + "\n(remplace claude-desktop par claude-code, codex, cursor, vscode, windsurf ou gemini ; sans -Ai le script propose un menu)"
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
         LOG.warn("Impossible de copier le script de connexion : {}", e.toString());
         scriptFile = FabricLoader.getInstance().getConfigDir().resolve("mcpbridge").resolve("connect-ai.ps1");
      }
   }
}
