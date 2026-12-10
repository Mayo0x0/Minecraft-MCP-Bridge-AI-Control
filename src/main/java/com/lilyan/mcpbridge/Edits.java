package com.lilyan.mcpbridge;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongList;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Clearable;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;

/** Undo snapshots of block edits and temporary chunk loading. All methods run on the server thread. */
final class Edits {
   static final int MAX_STEPS = 20;
   static final int MAX_BLOCKS = 200_000;
   static final int MAX_CHUNKS = 256;

   record Entry(BlockPos pos, BlockState state, CompoundTag blockEntity) {}

   /** entities = UUIDs of entities the edit added; undo removes them. */
   record Snapshot(String label, ResourceKey<Level> dimension, List<Entry> entries, List<UUID> entities, long time) {}

   private static final Deque<Snapshot> HISTORY = new ArrayDeque<>();
   private static int storedBlocks;

   /** Chunks force-loaded for a while (dimension -> packed chunk -> release time in ms). Wall clock, because a paused server does not tick. */
   private static final java.util.Map<ResourceKey<Level>, java.util.Map<Long, Long>> KEPT = new java.util.HashMap<>();

   private Edits() {
   }

   /** Keeps chunks force-loaded for some ticks so their entities get loaded. Chunks forced by someone else are left alone. */
   static void keepLoaded(ServerLevel l, List<ChunkPos> chunks, long millis) {
      java.util.Map<Long, Long> mine = KEPT.computeIfAbsent(l.dimension(), k -> new java.util.HashMap<>());
      long until = System.currentTimeMillis() + millis;
      for (ChunkPos c : chunks) {
         long p = ChunkPos.pack(c.x(), c.z());
         if (mine.containsKey(p) || !l.getForceLoadedChunks().contains(p)) {
            l.setChunkForced(c.x(), c.z(), true);
            mine.put(p, until);
         }
      }
   }

   /** Releases kept chunks whose time is up (all of them when the server stops). */
   static void releaseExpired(MinecraftServer s, boolean all) {
      if (KEPT.isEmpty()) {
         return;
      }
      long now = System.currentTimeMillis();
      KEPT.forEach((dim, mine) -> {
         ServerLevel l = s.getLevel(dim);
         mine.entrySet().removeIf(e -> {
            if (!all && e.getValue() > now) {
               return false;
            }
            if (l != null) {
               l.setChunkForced(ChunkPos.getX(e.getKey()), ChunkPos.getZ(e.getKey()), false);
            }
            return true;
         });
      });
      KEPT.values().removeIf(java.util.Map::isEmpty);
   }

   /** Loads (and force-loads) every chunk touching the X/Z box while action runs; chunks forced here are released afterwards. */
   static <T> T loaded(ServerLevel l, int x1, int z1, int x2, int z2, Supplier<T> action) {
      int cx0 = Math.min(x1, x2) >> 4, cx1 = Math.max(x1, x2) >> 4;
      int cz0 = Math.min(z1, z2) >> 4, cz1 = Math.max(z1, z2) >> 4;
      long chunks = (long)(cx1 - cx0 + 1) * (cz1 - cz0 + 1);
      if (chunks > MAX_CHUNKS) {
         throw new IllegalArgumentException("Area spans " + chunks + " chunks, max " + MAX_CHUNKS);
      }

      LongList forcedHere = new LongArrayList();
      try {
         for (int cx = cx0; cx <= cx1; cx++) {
            for (int cz = cz0; cz <= cz1; cz++) {
               if (!l.getForceLoadedChunks().contains(ChunkPos.pack(cx, cz))) {
                  l.setChunkForced(cx, cz, true);
                  forcedHere.add(ChunkPos.pack(cx, cz));
               }
               l.getChunk(cx, cz); // synchronous load so commands see the chunk in this tick
            }
         }
         return action.get();
      } finally {
         for (long p : forcedHere) {
            l.setChunkForced(ChunkPos.getX(p), ChunkPos.getZ(p), false);
         }
      }
   }

   static <T> T loaded(ServerLevel l, BlockPos a, BlockPos b, Supplier<T> action) {
      return loaded(l, a.getX(), a.getZ(), b.getX(), b.getZ(), action);
   }

   private static Entry capture(ServerLevel l, BlockPos pos) {
      BlockEntity be = l.getBlockEntity(pos);
      return new Entry(pos.immutable(), l.getBlockState(pos), be == null ? null : be.saveWithFullMetadata(l.registryAccess()));
   }

   /**
    * Runs an edit on the given positions and records the previous state of every position that actually changed.
    * Returns the action's message plus how many blocks changed.
    */
   static String tracked(ServerLevel l, String label, List<BlockPos> positions, Supplier<String> action) {
      return tracked(l, label, positions, null, action);
   }

   private static Set<UUID> entityIds(ServerLevel l, AABB box) {
      return l.getEntities((Entity)null, box, e -> !(e instanceof Player)).stream().map(Entity::getUUID).collect(Collectors.toSet());
   }

   /** Like tracked; when entityBox is set, entities that appear inside it during the edit are removed again on undo. */
   static String tracked(ServerLevel l, String label, List<BlockPos> positions, AABB entityBox, Supplier<String> action) {
      if (positions.size() > MAX_BLOCKS) {
         return action.get() + "\n(no undo: edit covers more than " + MAX_BLOCKS + " blocks)";
      }

      Set<UUID> entitiesBefore = entityBox == null ? Set.of() : entityIds(l, entityBox);
      List<Entry> before = new ArrayList<>(positions.size());
      for (BlockPos p : positions) {
         before.add(capture(l, p));
      }

      String msg = action.get();
      List<Entry> changed = new ArrayList<>();
      for (Entry e : before) {
         Entry now = capture(l, e.pos());
         if (now.state() != e.state() || !Objects.equals(now.blockEntity(), e.blockEntity())) {
            changed.add(e);
         }
      }

      List<UUID> added = new ArrayList<>();
      if (entityBox != null) {
         for (UUID id : entityIds(l, entityBox)) {
            if (!entitiesBefore.contains(id)) {
               added.add(id);
            }
         }
      }

      if (changed.isEmpty() && added.isEmpty()) {
         return msg + "\n(0 blocks changed)";
      }

      HISTORY.addLast(new Snapshot(label, l.dimension(), changed, added, System.currentTimeMillis()));
      storedBlocks += changed.size();
      while (HISTORY.size() > MAX_STEPS || storedBlocks > MAX_BLOCKS && HISTORY.size() > 1) {
         storedBlocks -= HISTORY.pollFirst().entries().size();
      }
      return msg + "\n(" + changed.size() + " blocks" + (added.isEmpty() ? "" : " and " + added.size() + " entities") + " changed, undo available)";
   }

   static List<Snapshot> history() {
      return new ArrayList<>(HISTORY);
   }

   /** Restores the most recent snapshot. Returns null when there is nothing to undo. */
   static String undoLast(MinecraftServer s) {
      Snapshot snap = HISTORY.pollLast();
      if (snap == null) {
         return null;
      }
      storedBlocks -= snap.entries().size();
      ServerLevel l = s.getLevel(snap.dimension());
      if (l == null) {
         throw new IllegalStateException("Dimension of this edit is gone: " + snap.dimension().identifier());
      }

      if (snap.entries().isEmpty()) {
         return snap.label() + " (" + removeEntities(l, snap) + " entities removed)";
      }

      int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
      for (Entry e : snap.entries()) {
         minX = Math.min(minX, e.pos().getX());
         maxX = Math.max(maxX, e.pos().getX());
         minZ = Math.min(minZ, e.pos().getZ());
         maxZ = Math.max(maxZ, e.pos().getZ());
      }

      int removed = loaded(l, minX, minZ, maxX, maxZ, () -> {
         int n = removeEntities(l, snap); // first, so item frames etc. don't drop as items when their wall changes
         write(l, snap.entries());
         return n;
      });
      return snap.label() + " (" + snap.entries().size() + " blocks restored" + (snap.entities().isEmpty() ? "" : ", " + removed + " entities removed") + ")";
   }

   /** Writes block states and block entities back exactly as given. Chunks must be loaded. */
   static void write(ServerLevel l, List<Entry> entries) {
      // no shape updates while restoring, so two-block parts (doors, beds) are not broken mid-way
      int flags = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SKIP_BLOCK_ENTITY_SIDEEFFECTS;
      for (Entry e : entries) {
         if (l.getBlockEntity(e.pos()) instanceof Clearable c) {
            c.clearContent(); // restoring must not drop the current contents as items
         }
         l.setBlock(e.pos(), e.state(), flags);
         if (e.blockEntity() != null) {
            BlockEntity be = BlockEntity.loadStatic(e.pos(), e.state(), e.blockEntity(), l.registryAccess());
            if (be != null) {
               l.setBlockEntity(be);
            }
         }
      }
   }

   /** Removes the entities an edit added, as far as they still exist and are loaded. */
   // shortcut: entities in chunks nobody is near may not be loaded yet (they load a few ticks after the chunk), those stay; wait-for-entities if that bites
   private static int removeEntities(ServerLevel l, Snapshot snap) {
      int n = 0;
      for (UUID id : snap.entities()) {
         Entity e = l.getEntity(id);
         if (e != null) {
            e.discard();
            n++;
         }
      }
      return n;
   }

   static List<BlockPos> box(int x1, int y1, int z1, int x2, int y2, int z2) {
      long vol = (long)(Math.abs(x2 - x1) + 1) * (Math.abs(y2 - y1) + 1) * (Math.abs(z2 - z1) + 1);
      if (vol > MAX_BLOCKS) {
         throw new IllegalArgumentException("Area has " + vol + " blocks, max " + MAX_BLOCKS);
      }
      List<BlockPos> out = new ArrayList<>((int)vol);
      for (BlockPos p : BlockPos.betweenClosed(x1, y1, z1, x2, y2, z2)) {
         out.add(p.immutable());
      }
      return out;
   }
}
