package com.lilyan.mcpbridge;

import java.io.DataInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import net.minecraft.world.level.dimension.DimensionType;

/**
 * Checks Backups.sectionStates against a real overworld region file of a 26.3 world:
 * the bottom layer must be bedrock, palettes must decode and the storage folder must match the save layout.
 * Usage: compile with the javac -cp from build/javac.args plus build/classes, run com.lilyan.mcpbridge.BackupsSelfTest <world folder>
 */
public class BackupsSelfTest {
   public static void main(String[] args) throws Exception {
      SharedConstants.tryDetectVersion();
      Bootstrap.bootStrap();
      Path world = Path.of(args[0]).toAbsolutePath().normalize();
      Path regionDir = DimensionType.getStorageFolder(Level.OVERWORLD, world).resolve("region");
      check(Files.isDirectory(regionDir), "storage folder exists: " + world.relativize(regionDir));

      int chunks = 0, bedrockColumns = 0, sections = 0;
      java.util.Set<BlockState> seen = new java.util.HashSet<>();
      try (var files = Files.list(regionDir)) {
         Path mca = files.filter(p -> p.toString().endsWith(".mca")).findFirst().orElseThrow();
         try (RegionFile rf = new RegionFile(new RegionStorageInfo("test", Level.OVERWORLD, "chunk"), mca, regionDir, false)) {
            for (int cx = 0; cx < 32 && chunks < 20; cx++) {
               for (int cz = 0; cz < 32 && chunks < 20; cz++) {
                  int rx = Integer.parseInt(mca.getFileName().toString().split("\\.")[1]);
                  int rz = Integer.parseInt(mca.getFileName().toString().split("\\.")[2]);
                  ChunkPos pos = new ChunkPos((rx << 5) + cx, (rz << 5) + cz);
                  CompoundTag chunk;
                  try (DataInputStream in = rf.getChunkDataInputStream(pos)) {
                     if (in == null) continue;
                     chunk = NbtIo.read(in);
                  }
                  if (!chunk.getStringOr("Status", "").endsWith("full")) continue;
                  chunks++;
                  check(chunk.getIntOr("DataVersion", -1) == SharedConstants.getCurrentVersion().dataVersion().version(), "data version matches");
                  ListTag secs = chunk.getListOrEmpty("sections");
                  for (int i = 0; i < secs.size(); i++) {
                     CompoundTag sec = secs.getCompoundOrEmpty(i);
                     BlockState[] states = Backups.sectionStates(sec);
                     if (states == null) continue;
                     sections++;
                     for (BlockState s : states) seen.add(s);
                     if (sec.getByteOr("Y", (byte)0) == -4) {
                        for (int c = 0; c < 256; c++) {
                           if (states[c] == Blocks.BEDROCK.defaultBlockState()) bedrockColumns++;
                        }
                     }
                  }
               }
            }
         }
      }
      check(chunks > 0, chunks + " full chunks read");
      check(bedrockColumns == chunks * 256, "bottom layer is all bedrock (" + bedrockColumns + "/" + chunks * 256 + ")");
      check(seen.size() > 10, sections + " sections decoded, " + seen.size() + " distinct block states");

      // entity files: what Backups.missingEntities reads (Entities list with id, Pos and a 4-int UUID)
      Path entityDir = DimensionType.getStorageFolder(Level.OVERWORLD, world).resolve("entities");
      int entities = 0, valid = 0;
      java.util.Set<java.util.UUID> uuids = new java.util.HashSet<>();
      try (var files = Files.list(entityDir)) {
         for (Path mca : files.filter(p -> p.toString().endsWith(".mca")).toList()) {
            int rx = Integer.parseInt(mca.getFileName().toString().split("\\.")[1]);
            int rz = Integer.parseInt(mca.getFileName().toString().split("\\.")[2]);
            try (RegionFile rf = new RegionFile(new RegionStorageInfo("test", Level.OVERWORLD, "entities"), mca, entityDir, false)) {
               for (int cx = 0; cx < 32; cx++) {
                  for (int cz = 0; cz < 32; cz++) {
                     CompoundTag chunk;
                     try (DataInputStream in = rf.getChunkDataInputStream(new ChunkPos((rx << 5) + cx, (rz << 5) + cz))) {
                        if (in == null) continue;
                        chunk = NbtIo.read(in);
                     }
                     ListTag list = chunk.getListOrEmpty("Entities");
                     for (int i = 0; i < list.size(); i++) {
                        CompoundTag e = list.getCompoundOrEmpty(i);
                        entities++;
                        int[] uuid = e.getIntArray("UUID").orElse(new int[0]);
                        double x = e.getListOrEmpty("Pos").getDoubleOr(0, Double.NaN);
                        if (!e.getStringOr("id", "").isEmpty() && uuid.length == 4 && !Double.isNaN(x)) {
                           valid++;
                           uuids.add(net.minecraft.core.UUIDUtil.uuidFromIntArray(uuid));
                        }
                     }
                  }
               }
            }
         }
      }
      check(entities > 0, entities + " saved entities found");
      check(valid == entities, "every entity has id, Pos and UUID (" + valid + "/" + entities + ")");
      check(uuids.size() == valid, "UUIDs are unique");
      System.out.println("ALL BACKUP CHECKS PASSED");
   }

   static void check(boolean ok, String what) {
      System.out.println((ok ? "OK   " : "FAIL ") + what);
      if (!ok) System.exit(1);
   }
}
