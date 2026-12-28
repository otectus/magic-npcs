package com.otectus.magicnpcs.core.runtime;

import com.otectus.magicnpcs.core.caster.ActionLease;
import com.otectus.magicnpcs.core.caster.ManagedCasterState;
import com.otectus.magicnpcs.core.caster.NpcActivityMarkers;
import com.otectus.magicnpcs.core.caster.ReconcileReason;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.Level;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Per-server runtime context owning the loaded-mob index, coalesced priority reconciliation queues,
 * staggered discovery scheduler, and action leases (R03, R09, A09, A11).
 *
 * <p>Strictly scoped to a single {@link MinecraftServer} lifetime: created on
 * {@code ServerAboutToStartEvent} and discarded on {@code ServerStoppedEvent}. Holds zero static
 * {@link ServerLevel} or {@link Entity} references across world transitions, so opening world A then
 * world B in the same client JVM starts with a completely clean slate (Q21).
 */
public final class ServerContext {

    private static volatile ServerContext current;

    private final MinecraftServer server;
    private final ActionLease leases = new ActionLease();

    /**
     * Compact per-dimension index of loaded mobs, keyed by dimension -> (UUID -> MobEntry).
     * Records live object identity hash so stale leave events cannot evict a replacement entity,
     * and reloads enqueue from stable UUID buckets rather than iterating {@code level.getAllEntities()}.
     */
    private final Map<ResourceKey<Level>, Map<UUID, MobEntry>> loadedByDimension = new LinkedHashMap<>();

    /** Compact type buckets for fast type-scoped discovery without scanning unrelated mobs. */
    private final Map<ResourceLocation, Set<MobKey>> loadedByType = new HashMap<>();

    /** Fast O(1) lookup of which loaded dimension holds an indexed mob UUID (for lease marker sync). */
    private final Map<UUID, ResourceKey<Level>> dimensionByActor = new HashMap<>();

    /** Duplicate live UUID quarantine set (R08: if two live objects share one UUID, quarantine mutations). */
    private final Set<UUID> duplicateLiveUuids = new LinkedHashSet<>();

    /** Priority queues: urgent (join/ownership/admin/safety revocations) drained before routine reload/discovery. */
    private final Deque<QueuedWork> urgentQueue = new ArrayDeque<>();
    private final Deque<QueuedWork> routineQueue = new ArrayDeque<>();
    private final Map<MobKey, QueuedWork> queuedIndex = new HashMap<>();

    /** Round-robin cursor over dimensions for routine queue seeding and discovery. */
    private int dimensionCursor = 0;

    /** Monotonic epoch incremented on combined catalog + config reloads. */
    private long catalogEpoch = 1L;

    /** Bounded recent-damage timestamps for living entities (used by dress_wounds 60-tick calm rule). */
    private final Map<UUID, Long> recentAnyDamageTick = new HashMap<>();

    /** Diagnostic counters for /magicnpcs training stats & performance verification (Q37). */
    private long totalReconciled;
    private long totalDiscoveryChecks;
    private long maxQueueAgeTicks;
    private int aidScansThisTick;
    private long aidScanTickStamp = Long.MIN_VALUE;
    private long aidScanSaturations;

    public record MobKey(ResourceKey<Level> dimension, UUID uuid) {}

    public record MobEntry(ResourceKey<Level> dimension, UUID uuid, ResourceLocation entityType,
                           int identityHash, int slot100) {}

    public record QueuedWork(ResourceKey<Level> dimension, UUID uuid, int expectedIdentityHash,
                             ReconcileReason reason, boolean urgent, long enqueuedTick, long epoch) {}

    private ServerContext(MinecraftServer server) {
        this.server = server;
        this.leases.setListener(new ActionLease.LeaseListener() {
            @Override
            public void onLeaseAcquired(ActionLease.Token token) {
                Entity entity = resolveLoadedEntity(token.actorUuid());
                if (entity == null) {
                    return;
                }
                NpcActivityMarkers.setBusy(entity, true);
                if (token.kind() == ActionLease.OwnerKind.AI_CAST
                        || token.kind() == ActionLease.OwnerKind.DETACHED_CAST) {
                    NpcActivityMarkers.setCasting(entity, true);
                }
            }

            @Override
            public void onLeaseReleased(ActionLease.Token token) {
                Entity entity = resolveLoadedEntity(token.actorUuid());
                if (entity == null) {
                    return;
                }
                boolean channelling = entity instanceof Mob mob
                        && ManagedCasterState.peek(mob) != null
                        && ManagedCasterState.peek(mob).channelling();
                if (!channelling) {
                    NpcActivityMarkers.setCasting(entity, false);
                    if (!leases.isBusy(token.actorUuid(), overworldGameTime())) {
                        NpcActivityMarkers.setBusy(entity, false);
                    }
                }
            }
        });
    }

    private Entity resolveLoadedEntity(UUID uuid) {
        if (server == null || uuid == null) {
            return null;
        }
        ResourceKey<Level> dim = dimensionByActor.get(uuid);
        if (dim != null) {
            ServerLevel level = server.getLevel(dim);
            if (level != null) {
                Entity ent = level.getEntity(uuid);
                if (ent != null) {
                    return ent;
                }
            }
        }
        for (ServerLevel level : server.getAllLevels()) {
            Entity ent = level.getEntity(uuid);
            if (ent != null) {
                return ent;
            }
        }
        return null;
    }

    public static ServerContext attach(MinecraftServer server) {
        ServerContext ctx = new ServerContext(server);
        current = ctx;
        return ctx;
    }

    public static ServerContext current() {
        return current;
    }

    /** Detach and clear all server-scoped structures on server stop. */
    public static void detach(MinecraftServer stopping) {
        ServerContext ctx = current;
        if (ctx != null && (stopping == null || ctx.server == stopping)) {
            ctx.clearAll();
            current = null;
        }
    }

    public MinecraftServer server() {
        return server;
    }

    public ActionLease leases() {
        return leases;
    }

    /** Overworld monotonic game time, per §13 R08 (never wall clock or dayTime). */
    public long overworldGameTime() {
        if (server == null) {
            return 0L;
        }
        ServerLevel overworld = server.overworld();
        return overworld != null ? overworld.getGameTime() : 0L;
    }

    public long catalogEpoch() {
        return catalogEpoch;
    }

    /** True when {@code uuid} is currently tracked as a loaded mob in any active dimension. */
    public boolean isMobLoaded(UUID uuid) {
        return uuid != null && (dimensionByActor.containsKey(uuid) || ManagedCasterState.isManaged(uuid));
    }

    public long bumpCatalogEpoch() {
        return ++catalogEpoch;
    }

    // --- Loaded mob index (join / leave / level unload) ------------------------------------------

    public void onMobJoin(ServerLevel level, Mob mob) {
        if (level == null || mob == null) {
            return;
        }
        ResourceKey<Level> dim = level.dimension();
        UUID uuid = mob.getUUID();
        int identity = System.identityHashCode(mob);
        ResourceLocation type = EntityType.getKey(mob.getType());

        Map<UUID, MobEntry> dimMap = loadedByDimension.computeIfAbsent(dim, k -> new LinkedHashMap<>());
        MobEntry prev = dimMap.get(uuid);
        if (prev != null && prev.identityHash() != identity) {
            // Two distinct live objects claim the same UUID simultaneously; check if old entity still alive.
            Entity existing = level.getEntity(uuid);
            if (existing != null && existing != mob && existing.isAlive() && !existing.isRemoved()) {
                duplicateLiveUuids.add(uuid);
            }
        }
        int slot = Math.floorMod(uuid.hashCode(), 100);
        MobEntry entry = new MobEntry(dim, uuid, type, identity, slot);
        dimMap.put(uuid, entry);
        dimensionByActor.put(uuid, dim);
        if (type != null) {
            loadedByType.computeIfAbsent(type, k -> new LinkedHashSet<>()).add(new MobKey(dim, uuid));
        }
        // Scrub any stale transient busy/casting markers left on disk from an unclean shutdown (SE-011).
        boolean channelling = ManagedCasterState.peek(mob) != null && ManagedCasterState.peek(mob).channelling();
        if (!channelling && !leases.isBusy(uuid, overworldGameTime())) {
            NpcActivityMarkers.clearAll(mob);
        }
    }

    public void onMobLeave(ServerLevel level, Mob mob) {
        if (level == null || mob == null) {
            return;
        }
        ResourceKey<Level> dim = level.dimension();
        UUID uuid = mob.getUUID();
        int identity = System.identityHashCode(mob);

        NpcActivityMarkers.clearAll(mob);

        Map<UUID, MobEntry> dimMap = loadedByDimension.get(dim);
        if (dimMap != null) {
            MobEntry currentEntry = dimMap.get(uuid);
            // R03: old leave events cannot evict a replacement entity with a different object identity!
            if (currentEntry != null && currentEntry.identityHash() == identity) {
                dimMap.remove(uuid);
                dimensionByActor.remove(uuid, dim);
                if (currentEntry.entityType() != null) {
                    Set<MobKey> bucket = loadedByType.get(currentEntry.entityType());
                    if (bucket != null) {
                        bucket.remove(new MobKey(dim, uuid));
                        if (bucket.isEmpty()) {
                            loadedByType.remove(currentEntry.entityType());
                        }
                    }
                }
                queuedIndex.remove(new MobKey(dim, uuid));
            }
        }
        duplicateLiveUuids.remove(uuid);
        leases.forceReleaseActor(uuid);
    }

    public void onLevelUnload(ServerLevel level) {
        if (level == null) {
            return;
        }
        ResourceKey<Level> dim = level.dimension();
        Map<UUID, MobEntry> removed = loadedByDimension.remove(dim);
        if (removed != null) {
            for (MobEntry e : removed.values()) {
                Entity ent = level.getEntity(e.uuid());
                if (ent != null) {
                    NpcActivityMarkers.clearAll(ent);
                }
                dimensionByActor.remove(e.uuid(), dim);
                if (e.entityType() != null) {
                    Set<MobKey> bucket = loadedByType.get(e.entityType());
                    if (bucket != null) {
                        bucket.remove(new MobKey(dim, e.uuid()));
                        if (bucket.isEmpty()) {
                            loadedByType.remove(e.entityType());
                        }
                    }
                }
                queuedIndex.remove(new MobKey(dim, e.uuid()));
                leases.forceReleaseActor(e.uuid());
            }
        }
        urgentQueue.removeIf(q -> q.dimension().equals(dim));
        routineQueue.removeIf(q -> q.dimension().equals(dim));
    }

    public boolean isDuplicateUuidQuarantined(UUID uuid) {
        return uuid != null && duplicateLiveUuids.contains(uuid);
    }

    // --- Coalesced priority reconciliation queue -------------------------------------------------

    public void enqueue(Mob mob, ReconcileReason reason, boolean urgent) {
        if (mob == null || !(mob.level() instanceof ServerLevel level)) {
            return;
        }
        enqueue(level.dimension(), mob.getUUID(), System.identityHashCode(mob), reason, urgent);
    }

    public void enqueue(ResourceKey<Level> dim, UUID uuid, int identityHash,
                        ReconcileReason reason, boolean urgent) {
        if (dim == null || uuid == null) {
            return;
        }
        MobKey key = new MobKey(dim, uuid);
        long now = overworldGameTime();
        QueuedWork existing = queuedIndex.get(key);
        if (existing != null) {
            // Coalesce: upgrade routine -> urgent or refresh generation/epoch if newer.
            if ((urgent && !existing.urgent()) || existing.expectedIdentityHash() != identityHash
                    || existing.epoch() != catalogEpoch) {
                QueuedWork updated = new QueuedWork(dim, uuid, identityHash, reason,
                        urgent || existing.urgent(), Math.min(existing.enqueuedTick(), now), catalogEpoch);
                queuedIndex.put(key, updated);
                if (updated.urgent() && !existing.urgent()) {
                    urgentQueue.addLast(updated);
                } else if (!updated.urgent()) {
                    routineQueue.addLast(updated);
                }
            }
            return;
        }
        QueuedWork work = new QueuedWork(dim, uuid, identityHash, reason, urgent, now, catalogEpoch);
        queuedIndex.put(key, work);
        if (urgent) {
            urgentQueue.addLast(work);
        } else {
            routineQueue.addLast(work);
        }
    }

    /**
     * Queue every indexed loaded mob round-robin across dimensions (no synchronous full-world scan
     * of {@code level.getAllEntities()}, R03).
     */
    public int enqueueAllIndexed(ReconcileReason reason, boolean urgent) {
        int count = 0;
        List<ResourceKey<Level>> dims = new ArrayList<>(loadedByDimension.keySet());
        if (dims.isEmpty()) {
            return 0;
        }
        int start = Math.floorMod(dimensionCursor++, dims.size());
        for (int i = 0; i < dims.size(); i++) {
            ResourceKey<Level> dim = dims.get((start + i) % dims.size());
            Map<UUID, MobEntry> entries = loadedByDimension.get(dim);
            if (entries == null || entries.isEmpty()) {
                continue;
            }
            for (MobEntry e : List.copyOf(entries.values())) {
                enqueue(e.dimension(), e.uuid(), e.identityHash(), reason, urgent);
                count++;
            }
        }
        return count;
    }

    /**
     * Poll up to {@code budget} live mobs to reconcile, draining urgent items ahead of routine items,
     * validating both UUID and live object identity.
     */
    public List<ResolvedWork> pollBatch(int budget) {
        List<ResolvedWork> out = new ArrayList<>(Math.min(budget, 64));
        long now = overworldGameTime();
        while (out.size() < budget && (!urgentQueue.isEmpty() || !routineQueue.isEmpty())) {
            QueuedWork work = !urgentQueue.isEmpty() ? urgentQueue.pollFirst() : routineQueue.pollFirst();
            if (work == null) {
                break;
            }
            MobKey key = new MobKey(work.dimension(), work.uuid());
            QueuedWork latest = queuedIndex.get(key);
            // Drop superseded duplicate queue entries.
            if (latest == null || latest != work) {
                continue;
            }
            queuedIndex.remove(key);
            long age = Math.max(0L, now - work.enqueuedTick());
            if (age > maxQueueAgeTicks) {
                maxQueueAgeTicks = age;
            }
            ServerLevel level = server.getLevel(work.dimension());
            if (level == null) {
                continue;
            }
            Entity entity = level.getEntity(work.uuid());
            if (!(entity instanceof Mob mob) || !mob.isAlive() || mob.isRemoved()) {
                continue;
            }
            if (work.expectedIdentityHash() != 0 && System.identityHashCode(mob) != work.expectedIdentityHash()) {
                // Entity object was replaced; refresh index entry and keep going on the new live object.
                onMobJoin(level, mob);
            }
            out.add(new ResolvedWork(level, mob, work.reason()));
            totalReconciled++;
        }
        return out;
    }

    public record ResolvedWork(ServerLevel level, Mob mob, ReconcileReason reason) {}

    /**
     * Collect up to {@code maxCount} loaded mobs scheduled for periodic contextual/career/rank refresh
     * in the current 100-tick slot ({@code gameTime % 100}), spread deterministically by UUID hash (R09).
     */
    public List<Mob> collectDueDiscoveryMobs(int maxCount) {
        if (maxCount <= 0 || loadedByDimension.isEmpty()) {
            return List.of();
        }
        int slot = (int) Math.floorMod(overworldGameTime(), 100L);
        List<Mob> due = new ArrayList<>(Math.min(maxCount, 64));
        List<ResourceKey<Level>> dims = new ArrayList<>(loadedByDimension.keySet());
        int start = Math.floorMod(dimensionCursor++, dims.size());
        for (int i = 0; i < dims.size() && due.size() < maxCount; i++) {
            ResourceKey<Level> dim = dims.get((start + i) % dims.size());
            ServerLevel level = server.getLevel(dim);
            if (level == null) {
                continue;
            }
            Map<UUID, MobEntry> entries = loadedByDimension.get(dim);
            if (entries == null || entries.isEmpty()) {
                continue;
            }
            List<MobEntry> entryList = new ArrayList<>(entries.values());
            int entryTotal = entryList.size();
            int entryStart = Math.floorMod(dimensionCursor + slot, entryTotal);
            for (int j = 0; j < entryTotal; j++) {
                if (due.size() >= maxCount) {
                    break;
                }
                MobEntry e = entryList.get((entryStart + j) % entryTotal);
                if (e.slot100() != slot) {
                    continue;
                }
                Entity ent = level.getEntity(e.uuid());
                if (ent instanceof Mob mob && mob.isAlive() && !mob.isRemoved()) {
                    due.add(mob);
                    totalDiscoveryChecks++;
                }
            }
        }
        return due;
    }

    /**
     * Collect loaded mobs falling in the staggered {@code interval}-tick slot (e.g. 20 ticks for
     * practical care helpers) deterministically by UUID hash, never iterating unloaded chunks.
     */
    public List<Mob> collectStaggeredMobs(int interval, long now) {
        int period = Math.max(1, interval);
        if (loadedByDimension.isEmpty()) {
            return List.of();
        }
        int targetSlot = (int) Math.floorMod(now, period);
        List<Mob> due = new ArrayList<>();
        for (Map.Entry<ResourceKey<Level>, Map<UUID, MobEntry>> dimEntry : loadedByDimension.entrySet()) {
            ServerLevel level = server.getLevel(dimEntry.getKey());
            if (level == null || dimEntry.getValue().isEmpty()) {
                continue;
            }
            for (MobEntry e : dimEntry.getValue().values()) {
                if (Math.floorMod(e.uuid().hashCode(), period) != targetSlot) {
                    continue;
                }
                Entity ent = level.getEntity(e.uuid());
                if (ent instanceof Mob mob && mob.isAlive() && !mob.isRemoved()) {
                    due.add(mob);
                }
            }
        }
        return due;
    }

    public void recordLivingDamage(UUID uuid, long now) {
        if (uuid == null) return;
        if (recentAnyDamageTick.size() > 2048) {
            recentAnyDamageTick.entrySet().removeIf(e -> (now - e.getValue()) > 400L);
        }
        recentAnyDamageTick.put(uuid, now);
    }

    public boolean wasDamagedWithin(UUID uuid, long now, long windowTicks) {
        if (uuid == null) return false;
        Long t = recentAnyDamageTick.get(uuid);
        return t != null && (now - t) < windowTicks;
    }

    /**
     * Consume one unit of the per-tick new-aid-scan budget ({@code performance.aidScansPerTick}, default 16).
     * Returns false when the tick budget is exhausted (and increments the saturation diagnostic counter).
     */
    public boolean tryConsumeAidScanBudget(int budgetPerTick) {
        long now = overworldGameTime();
        if (now != aidScanTickStamp) {
            aidScanTickStamp = now;
            aidScansThisTick = 0;
        }
        if (aidScansThisTick >= Math.max(1, budgetPerTick)) {
            aidScanSaturations++;
            return false;
        }
        aidScansThisTick++;
        return true;
    }

    // --- Stats & cleanup -------------------------------------------------------------------------

    public int pendingCount() {
        return queuedIndex.size();
    }

    public int indexedMobCount() {
        int sum = 0;
        for (Map<UUID, MobEntry> m : loadedByDimension.values()) {
            sum += m.size();
        }
        return sum;
    }

    public long maxQueueAgeTicks() { return maxQueueAgeTicks; }
    public long totalReconciled() { return totalReconciled; }
    public long totalDiscoveryChecks() { return totalDiscoveryChecks; }
    public long aidScanSaturations() { return aidScanSaturations; }

    public void clearAll() {
        leases.clear();
        loadedByDimension.clear();
        loadedByType.clear();
        dimensionByActor.clear();
        duplicateLiveUuids.clear();
        urgentQueue.clear();
        routineQueue.clear();
        queuedIndex.clear();
        recentAnyDamageTick.clear();
        maxQueueAgeTicks = 0L;
        aidScansThisTick = 0;
    }
}
