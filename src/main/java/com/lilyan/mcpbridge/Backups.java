package com.lilyan.mcpbridge;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.stream.Stream;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityProcessor;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.TagValueInput;

/** Reads the backups of the Just Enough Backups mod and restores parts of the world from them. */
final class Backups {
   static final int MAX_VOLUME = 4_000_000;
   private static final String METADATA = "justenoughbackups.data";

   record Backup(String id, String type, String createdAt, String base, String reason, Path zip) {}

   private Backups() {
   }

   /** backups/<world>/ as configured in config/justenoughbackups.json. */
   static Path dir(MinecraftServer s) {
      String configured = "backups/";
      Path cfg = FabricLoader.getInstance().getConfigDir().resolve("justenoughbackups.json");
      if (Files.isRegularFile(cfg)) {
         try {
            JsonObject o = JsonParser.parseString(Files.readString(cfg)).getAsJsonObject();
            if (o.has("backupDirectory")) {
               configured = o.get("backupDirectory").getAsString();
            }
         } catch (Exception e) {
            McpBridgeMod.LOG.warn("Unreadable justenoughbackups.json: {}", e.toString());
         }
      }
      Path p = Path.of(configured);
      Path root = (p.isAbsolute() ? p : FabricLoader.getInstance().getGameDir().resolve(p)).normalize();
      Path world = s.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
      return root.resolve(world.getFileName().toString());
   }

   /** All backups, newest first. */
   static List<Backup> list(MinecraftServer s) throws IOException {
      if (!FabricLoader.getInstance().isModLoaded("justenoughbackups")) {
         throw new IllegalStateException("The Just Enough Backups mod is not installed");
      }
      Path dir = dir(s);
      if (!Files.isDirectory(dir)) {
         throw new IllegalStateException("No backups yet (folder missing: " + dir + ")");
      }
      List<Backup> out = new ArrayList<>();
      try (Stream<Path> files = Files.list(dir)) {
         for (Path zip : files.filter(p -> p.getFileName().toString().endsWith(".zip")).toList()) {
            try (Zip z = new Zip(zip)) {
               byte[] meta = z.read(METADATA);
               if (meta == null) {
                  continue;
               }
               JsonObject m = JsonParser.parseString(new String(meta, StandardCharsets.UTF_8)).getAsJsonObject().getAsJsonObject("manifest");
               if (m != null && m.has("id") && m.has("type")) {
                  out.add(new Backup(str(m, "id"), str(m, "type"), str(m, "createdAt"), str(m, "baseBackupId"), str(m, "reason"), zip));
               }
            } catch (Exception e) {
               McpBridgeMod.LOG.warn("Skipping unreadable backup {}: {}", zip, e.toString());
            }
         }
      }
      out.sort(Comparator.comparing((Backup b) -> b.createdAt() == null ? "" : b.createdAt()).reversed());
      return out;
   }

   private static String str(JsonObject o, String k) {
      JsonElement e = o.get(k);
      return e == null || e.isJsonNull() ? null : e.getAsString();
   }

   static Backup find(List<Backup> all, String wanted) {
      if (all.isEmpty()) {
         throw new IllegalStateException("There are no backups");
      }
      if (wanted == null || wanted.isBlank() || wanted.equals("latest")) {
         return all.get(0);
      }
      for (Backup b : all) {
         if (b.id().equals(wanted) || b.zip().getFileName().toString().equals(wanted)) {
            return b;
         }
      }
      throw new IllegalArgumentException("Backup not found: " + wanted + " (see list_backups)");
   }

   /** The backup and its bases down to the full backup, newest first. */
   static List<Backup> chain(List<Backup> all, Backup target) {
      Map<String, Backup> byId = new HashMap<>();
      all.forEach(b -> byId.put(b.id(), b));
      List<Backup> chain = new ArrayList<>();
      for (Backup b = target; b != null; b = byId.get(b.base())) {
         if (chain.contains(b)) {
            throw new IllegalStateException("Cyclic backup chain at " + b.id());
         }
         chain.add(b);
         if (b.type().equalsIgnoreCase("FULL")) {
            return chain;
         }
         if (b.base() == null) {
            break;
         }
      }
      throw new IllegalStateException("Backup " + target.id() + " has no full base backup");
   }

   static JsonArray json(List<Backup> all) {
      JsonArray arr = new JsonArray();
      for (Backup b : all) {
         JsonObject o = new JsonObject();
         o.addProperty("id", b.id());
         o.addProperty("type", b.type());
         o.addProperty("created", b.createdAt());
         if (b.reason() != null) {
            o.addProperty("reason", b.reason());
         }
         if (b.base() != null) {
            o.addProperty("based_on", b.base());
         }
         o.addProperty("file", b.zip().getFileName().toString());
         arr.add(o);
      }
      return arr;
   }

   /**
    * Compares the box with the backup and returns the blocks that differ, in backup state.
    * Positions in chunks that the backup does not contain are skipped.
    */
   static List<Edits.Entry> diff(ServerLevel l, List<Backup> chain, int x1, int y1, int z1, int x2, int y2, int z2, Map<String, Integer> skipped) throws IOException {
      int minX = Math.min(x1, x2), maxX = Math.max(x1, x2), minZ = Math.min(z1, z2), maxZ = Math.max(z1, z2);
      int minY = Math.max(Math.min(y1, y2), l.getMinY()), maxY = Math.min(Math.max(y1, y2), l.getMaxY());
      List<Edits.Entry> out = new ArrayList<>();
      forEachChunk(l, chain, "region", minX, minZ, maxX, maxZ, skipped, (cx, cz, chunk) -> diffChunk(l, chunk, cx, cz, minX, minY, minZ, maxX, maxY, maxZ, out));
      return out;
   }

   /**
    * Entities that were inside the box in the backup and no longer exist in the world (matched by UUID), as saved tags
    * (passengers included). Players are never in these files.
    */
   static List<CompoundTag> missingEntities(ServerLevel l, List<Backup> chain, int x1, int y1, int z1, int x2, int y2, int z2, Map<String, Integer> skipped, List<ChunkPos> pending)
      throws IOException {
      int minX = Math.min(x1, x2), maxX = Math.max(x1, x2), minZ = Math.min(z1, z2), maxZ = Math.max(z1, z2);
      int minY = Math.min(y1, y2), maxY = Math.max(y1, y2);
      List<CompoundTag> out = new ArrayList<>();
      forEachChunk(l, chain, "entities", minX, minZ, maxX, maxZ, skipped, (cx, cz, chunk) -> {
         ListTag list = chunk.getListOrEmpty("Entities");
         if (!list.isEmpty() && !l.areEntitiesLoaded(ChunkPos.pack(cx, cz))) {
            // entities load a few ticks after their chunk; comparing now would respawn ones that still exist
            skipped.merge("chunks whose entities are still loading (call again in about 5 seconds)", 1, Integer::sum);
            pending.add(new ChunkPos(cx, cz));
            return;
         }
         for (int i = 0; i < list.size(); i++) {
            CompoundTag e = list.getCompoundOrEmpty(i);
            ListTag pos = e.getListOrEmpty("Pos");
            double x = pos.getDoubleOr(0, Double.NaN), y = pos.getDoubleOr(1, Double.NaN), z = pos.getDoubleOr(2, Double.NaN);
            if (!(x >= minX && x < maxX + 1 && y >= minY && y < maxY + 1 && z >= minZ && z < maxZ + 1)) {
               continue;
            }
            int[] uuid = e.getIntArray("UUID").orElse(null);
            if (uuid == null || uuid.length != 4 || l.getEntity(UUIDUtil.uuidFromIntArray(uuid)) == null) {
               out.add(e);
            }
         }
      });
      return out;
   }

   /** Spawns saved entities with their original UUIDs. Returns how many were added. */
   // shortcut: an animal that walked into an unloaded chunk still exists there; spawning it again is refused by the game only if that chunk is loaded. Rare; check entity storage if it bites
   static int spawn(ServerLevel l, List<CompoundTag> entities) {
      int n = 0;
      for (CompoundTag tag : entities) {
         Entity e = EntityType.loadEntityRecursive(TagValueInput.create(ProblemReporter.DISCARDING, l.registryAccess(), tag), l, EntitySpawnReason.LOAD, EntityProcessor.NOP);
         if (e != null && l.tryAddFreshEntityWithPassengers(e)) {
            n++;
         }
      }
      return n;
   }

   interface ChunkVisitor {
      void visit(int cx, int cz, CompoundTag chunk);
   }

   /** Reads every chunk of the box from the newest backup in the chain that has its region file. folder: region or entities. */
   private static void forEachChunk(ServerLevel l, List<Backup> chain, String folder, int minX, int minZ, int maxX, int maxZ, Map<String, Integer> skipped, ChunkVisitor visitor)
      throws IOException {
      Path worldRoot = l.getServer().getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
      String dir = worldRoot.relativize(DimensionType.getStorageFolder(l.dimension(), worldRoot).resolve(folder).toAbsolutePath().normalize())
         .toString().replace('\\', '/');
      int dataVersion = SharedConstants.getCurrentVersion().dataVersion().version();

      for (int rx = minX >> 9; rx <= maxX >> 9; rx++) {
         for (int rz = minZ >> 9; rz <= maxZ >> 9; rz++) {
            byte[] mca = newest(chain, dir + "/r." + rx + "." + rz + ".mca");
            if (mca == null) {
               skipped.merge(folder + " file missing in backup", 1, Integer::sum);
               continue;
            }
            Path tmp = Files.createTempFile("mcpbridge-", ".mca");
            try {
               Files.write(tmp, mca);
               try (RegionFile region = new RegionFile(new RegionStorageInfo("backup", l.dimension(), folder.equals("region") ? "chunk" : folder), tmp, tmp.getParent(), false)) {
                  for (int cx = Math.max(minX >> 4, rx << 5); cx <= Math.min(maxX >> 4, (rx << 5) + 31); cx++) {
                     for (int cz = Math.max(minZ >> 4, rz << 5); cz <= Math.min(maxZ >> 4, (rz << 5) + 31); cz++) {
                        CompoundTag chunk;
                        try (DataInputStream in = region.getChunkDataInputStream(new ChunkPos(cx, cz))) {
                           if (in == null) {
                              if (folder.equals("region")) {
                                 skipped.merge("chunk missing in backup", 1, Integer::sum);
                              }
                              continue; // no entity data simply means no entities there
                           }
                           chunk = NbtIo.read(in);
                        }
                        if (chunk.getIntOr("DataVersion", -1) != dataVersion) {
                           throw new IllegalStateException("Chunk " + cx + "," + cz + " in the backup has data version " + chunk.getIntOr("DataVersion", -1)
                              + ", the server runs " + dataVersion + ". Restoring across Minecraft versions is not supported.");
                        }
                        visitor.visit(cx, cz, chunk);
                     }
                  }
               }
            } finally {
               Files.deleteIfExists(tmp);
            }
         }
      }
   }

   private static void diffChunk(ServerLevel l, CompoundTag chunk, int cx, int cz,
      int minX, int minY, int minZ, int maxX, int maxY, int maxZ, List<Edits.Entry> out) {
      Map<BlockPos, CompoundTag> blockEntities = new HashMap<>();
      ListTag bes = chunk.getListOrEmpty("block_entities");
      for (int i = 0; i < bes.size(); i++) {
         CompoundTag t = bes.getCompoundOrEmpty(i);
         blockEntities.put(new BlockPos(t.getIntOr("x", 0), t.getIntOr("y", 0), t.getIntOr("z", 0)), t);
      }

      int x0 = Math.max(minX, cx << 4), x1 = Math.min(maxX, (cx << 4) + 15);
      int z0 = Math.max(minZ, cz << 4), z1 = Math.min(maxZ, (cz << 4) + 15);
      ListTag sections = chunk.getListOrEmpty("sections");
      for (int i = 0; i < sections.size(); i++) {
         CompoundTag sec = sections.getCompoundOrEmpty(i);
         int sy = sec.getByteOr("Y", (byte)0);
         int y0 = Math.max(minY, sy << 4), y1 = Math.min(maxY, (sy << 4) + 15);
         if (y0 > y1) {
            continue;
         }
         BlockState[] section = sectionStates(sec);
         if (section == null) {
            continue; // section without block data: nothing to compare
         }

         for (int y = y0; y <= y1; y++) {
            for (int z = z0; z <= z1; z++) {
               for (int x = x0; x <= x1; x++) {
                  BlockState want = section[((y & 15) * 16 + (z & 15)) * 16 + (x & 15)];
                  if (want == null) {
                     continue; // block of a removed mod
                  }
                  BlockPos pos = new BlockPos(x, y, z);
                  CompoundTag wantBe = blockEntities.get(pos);
                  BlockState now = l.getBlockState(pos);
                  if (now != want) {
                     out.add(new Edits.Entry(pos, want, wantBe));
                  } else if (wantBe != null) {
                     BlockEntity be = l.getBlockEntity(pos);
                     CompoundTag nowBe = be == null ? null : be.saveWithFullMetadata(l.registryAccess());
                     if (!sameBlockEntity(nowBe, wantBe)) {
                        out.add(new Edits.Entry(pos, want, wantBe));
                     }
                  }
               }
            }
         }
      }
   }

   /** The 4096 block states of a saved chunk section, index (y*16+z)*16+x; null if it has no block data. */
   /** Entries whose block no longer exists (mod removed) are null and get skipped. */
   static BlockState[] sectionStates(CompoundTag sec) {
      CompoundTag states = sec.getCompoundOrEmpty("block_states");
      ListTag palette = states.getListOrEmpty("palette");
      if (palette.isEmpty()) {
         return null;
      }
      BlockState[] pal = new BlockState[palette.size()];
      for (int p = 0; p < pal.length; p++) {
         // 26.x palette entries are "ns:id" or {id, properties}; the game's own codec reads both
         pal[p] = BlockState.CODEC.parse(NbtOps.INSTANCE, palette.get(p)).result().orElse(null);
      }
      BlockState[] out = new BlockState[4096];
      long[] data = states.getLongArray("data").orElse(null);
      if (data == null || pal.length == 1) {
         java.util.Arrays.fill(out, pal[0]);
         return out;
      }
      // values never span two longs (since 1.16)
      int bits = Math.max(4, 32 - Integer.numberOfLeadingZeros(pal.length - 1));
      int perLong = 64 / bits;
      long mask = (1L << bits) - 1;
      for (int i = 0; i < 4096; i++) {
         int v = (int)((data[i / perLong] >>> (i % perLong * bits)) & mask);
         out[i] = v < pal.length ? pal[v] : pal[0];
      }
      return out;
   }

   /** Ignores the bookkeeping keys that differ between a saved and a live block entity. */
   private static boolean sameBlockEntity(CompoundTag now, CompoundTag saved) {
      if (now == null) {
         return false;
      }
      CompoundTag a = now.copy(), b = saved.copy();
      for (String k : List.of("keepPacked", "components")) {
         if (!a.contains(k) || !b.contains(k)) {
            a.remove(k);
            b.remove(k);
         }
      }
      return Objects.equals(a, b);
   }

   /** The file from the newest backup in the chain that contains it. */
   private static byte[] newest(List<Backup> chain, String name) throws IOException {
      for (Backup b : chain) {
         try (Zip z = new Zip(b.zip())) {
            byte[] data = z.read(name);
            if (data != null) {
               return data;
            }
         }
      }
      return null;
   }

   /** Counts per entity type, for a short summary. */
   static JsonObject entitySummary(List<CompoundTag> entities) {
      Map<String, Integer> counts = new TreeMap<>();
      entities.forEach(e -> counts.merge(e.getStringOr("id", "?"), 1, Integer::sum));
      JsonObject o = new JsonObject();
      counts.forEach(o::addProperty);
      return o;
   }

   /** Counts per block id, for a short summary. */
   static JsonObject summary(List<Edits.Entry> entries) {
      Map<String, Integer> counts = new TreeMap<>();
      for (Edits.Entry e : entries) {
         counts.merge(BuiltInRegistries.BLOCK.getKey(e.state().getBlock()).toString(), 1, Integer::sum);
      }
      JsonObject o = new JsonObject();
      counts.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed()).limit(20).forEach(en -> o.addProperty(en.getKey(), en.getValue()));
      return o;
   }

   /**
    * Zip reader. Uses commons-compress from Just Enough Backups (via reflection) because its zips may use Zstandard,
    * which java.util.zip cannot read; falls back to java.util.zip.
    */
   private static final class Zip implements Closeable {
      private final Object zip;
      private final java.util.zip.ZipFile plain;

      Zip(Path p) throws IOException {
         Object z = null;
         try {
            Class<?> c = Class.forName("org.apache.commons.compress.archivers.zip.ZipFile", true, Backups.class.getClassLoader());
            z = c.getConstructor(java.io.File.class).newInstance(p.toFile());
         } catch (ClassNotFoundException e) {
            // no commons-compress: plain zip only
         } catch (ReflectiveOperationException e) {
            throw new IOException("Cannot open " + p + ": " + (e.getCause() != null ? e.getCause() : e), e);
         }
         this.zip = z;
         this.plain = z == null ? new java.util.zip.ZipFile(p.toFile()) : null;
      }

      /** Entry contents, or null if the zip has no such entry. */
      byte[] read(String name) throws IOException {
         if (plain != null) {
            java.util.zip.ZipEntry e = plain.getEntry(name);
            if (e == null) {
               return null;
            }
            try (InputStream in = plain.getInputStream(e)) {
               return in.readAllBytes();
            }
         }
         try {
            Method getEntry = zip.getClass().getMethod("getEntry", String.class);
            Object e = getEntry.invoke(zip, name);
            if (e == null) {
               return null;
            }
            Method getInputStream = zip.getClass().getMethod("getInputStream", Class.forName("org.apache.commons.compress.archivers.zip.ZipArchiveEntry", true, Backups.class.getClassLoader()));
            try (InputStream in = (InputStream)getInputStream.invoke(zip, e)) {
               return in.readAllBytes();
            }
         } catch (ReflectiveOperationException e) {
            throw new IOException("Cannot read " + name + ": " + (e.getCause() != null ? e.getCause() : e), e);
         }
      }

      @Override
      public void close() throws IOException {
         if (plain != null) {
            plain.close();
         } else if (zip instanceof Closeable c) {
            c.close();
         }
      }
   }
}
