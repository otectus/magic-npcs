package com.otectus.magicnpcs.core.caster;

import com.otectus.magicnpcs.core.assignment.AssignmentPlan;
import com.otectus.magicnpcs.core.assignment.OwnedChanges;
import com.otectus.magicnpcs.core.persistence.FieldRecords;
import com.otectus.magicnpcs.core.util.LineOfFire;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Mob;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The combat state Magic NPCs owns for one managed caster, held <em>outside</em> the {@code Goal}
 * instance so replacing the goal does not reset it.
 *
 * <p>0.6.1 kept the per-spell cooldown map and the decision deadline as fields on
 * {@code NpcSpellAttackGoal}, and refilled mana through {@code IronsBridge.initMana} on every
 * {@code applyLoadout}. A {@code /reload} removed and recreated the goal, so it silently healed every
 * caster's mana to full, cleared every cooldown, and reset the decision cadence — a datapack edit
 * changed the fight in progress, and a burst of casts could follow immediately (audit RCN-002).
 * Reconciliation now updates this record in place and only initialises mana on a caster's
 * <em>first</em> activation.
 *
 * <p>Keyed by entity UUID and in-memory only: cooldown deadlines are level game-time values, which
 * are meaningful only while that level is loaded. That is the right scope — an entity that unloads is
 * no longer in a fight — and nothing here is persisted. Entries are dropped when the mob is removed.
 *
 * <p>Vanilla-only, so the core and the reconciler share it without touching Iron's.
 */
public final class ManagedCasterState {

    private static final Map<UUID, ManagedCasterState> STATES = new ConcurrentHashMap<>();

    /**
     * Canonical spell id → the level game time at which it comes off cooldown.
     *
     * <p>Two things changed here in 0.9.1. The deadline is a {@code long} on the level's game-time
     * clock rather than an {@code int} on {@code mob.tickCount}: {@code CooldownResolver} can return
     * {@link Integer#MAX_VALUE} for a deliberately enormous authored cooldown, and adding that to a
     * tick count overflowed straight past the comparison into "ready now" — a large positive cooldown
     * made a spell <em>faster</em> (roadmap MN-017). The key is the spell's canonical registry id
     * rather than whatever the loadout author typed, so an alias and its canonical form share one
     * cooldown instead of handing the caster two (MN-005).
     */
    private final Map<ResourceLocation, Long> readyAtGameTime = new HashMap<>();

    private final UUID actorUuid;
    private int catalogGeneration = -1;
    private ResourceLocation loadoutSource;
    private String loadoutHash;
    private boolean manaInitialised;
    private boolean nativeAttackSuppressed;
    private boolean selfDefenseGranted;
    private boolean channelling;
    private int nextDecisionTick;
    private boolean idleScheduled;
    private int lastGoalHeartbeat = Integer.MIN_VALUE;
    private ReconcileResult lastResult;
    private boolean heldForTest;
    private final OwnedChanges owned = new OwnedChanges();
    private int lastKnownAdapterLevel = -1;
    private ResourceLocation lastKnownProfession;
    private int lastKnownVillageId = Integer.MIN_VALUE;
    private boolean lastKnownGuardState;
    private boolean trackedResidentSnapshot;
    private int stationaryTicks = 0;
    private long lastSafetyBlockTick = Long.MIN_VALUE;
    private long lastThreatAttackerTick = Long.MIN_VALUE;
    private UUID lastThreatAttackerUuid;
    private long lastPlayerInjuryTick = Long.MIN_VALUE;

    /** Per-caster shared recovery deadline across all spells (0.9.4 F-01 opt-in cadence control). */
    private long sharedCastReadyAtGameTime;

    /** Bounded per-spell consecutive runtime-exception backoff (0.9.4 A3 fault isolation). */
    private static final int MAX_TRACKED_ERROR_SPELLS = 64;
    private static final long BASE_ERROR_BACKOFF_TICKS = 40L;
    private static final long MAX_ERROR_BACKOFF_TICKS = 600L;
    private final Map<ResourceLocation, Integer> spellErrorCounts = new HashMap<>();
    private final Map<ResourceLocation, Long> spellErrorBackoffUntil = new HashMap<>();

    /** Active encounter phase id and latched once-per-encounter phases (0.9.4 F-02). */
    private String activePhaseId;
    private final java.util.Set<String> latchedPhases = new java.util.LinkedHashSet<>();
    private int entityIdentityHash;

    /** Same-tick LineOfFire scan cache avoiding redundant 40-block entity scans on one tick. */
    private long cachedLofTick = Long.MIN_VALUE;
    private UUID cachedLofTargetUuid;
    private double cachedLofCx, cachedLofCy, cachedLofCz;
    private double cachedLofTx, cachedLofTy, cachedLofTz;
    private double cachedLofRadius;
    private LineOfFire.Geometry cachedLofGeometry;
    private LineOfFire.Scan cachedLofScan;

    private ManagedCasterState(UUID actorUuid) {
        this.actorUuid = actorUuid;
    }

    /**
     * An unregistered, empty state for unit tests only — the constructor is private and
     * {@link #of(Mob)} needs a real {@code Mob}. Never placed in the static map, so a test can
     * exercise the decision cadence without a world.
     */
    static ManagedCasterState forTest() {
        return new ManagedCasterState(null);
    }

    /** @return the state for {@code mob}, creating an empty one on first use. */
    public static ManagedCasterState of(Mob mob) {
        ManagedCasterState st = STATES.computeIfAbsent(mob.getUUID(), ManagedCasterState::new);
        st.entityIdentityHash = System.identityHashCode(mob);
        return st;
    }

    /** @return the state for {@code mob}, or {@code null} if it has never been managed. */
    public static ManagedCasterState peek(Mob mob) {
        return STATES.get(mob.getUUID());
    }

    /** True when {@code actorUuid} currently has live in-memory managed state. */
    public static boolean isManaged(UUID actorUuid) {
        return actorUuid != null && STATES.containsKey(actorUuid);
    }

    /** Drop a mob's state when it leaves the world, verifying exact entity instance identity. */
    public static void forget(Mob mob) {
        if (mob == null) {
            return;
        }
        int idHash = System.identityHashCode(mob);
        STATES.computeIfPresent(mob.getUUID(), (uuid, st) ->
                (st.entityIdentityHash == 0 || st.entityIdentityHash == idHash) ? null : st);
    }

    /** Drop everything — server shutdown, or a world unload. */
    public static void clearAll() {
        STATES.clear();
    }

    /** How many mobs currently have managed state, for the {@code /magicnpcs config} report. */
    public static int trackedCount() {
        return STATES.size();
    }

    // --- identity -----------------------------------------------------------------------------

    /** The catalog generation this caster's installed loadout came from. */
    public int catalogGeneration() {
        return catalogGeneration;
    }

    public ResourceLocation loadoutSource() {
        return loadoutSource;
    }

    public String loadoutHash() {
        return loadoutHash;
    }

    /**
     * @return true when {@code hash} is exactly what this caster is already running, so a reconcile
     *         can leave the goal, mana and cooldowns alone. This is the check that makes a
     *         no-op {@code /reload} genuinely a no-op.
     */
    public boolean matches(ResourceLocation source, String hash) {
        return hash != null && hash.equals(loadoutHash)
                && (source == null ? loadoutSource == null : source.equals(loadoutSource));
    }

    /** Record the loadout identity this caster is now running. */
    public void adopt(ResourceLocation source, String hash, int generation) {
        this.loadoutSource = source;
        this.loadoutHash = hash;
        this.catalogGeneration = generation;
    }

    // --- mana ---------------------------------------------------------------------------------

    /**
     * @return true the first time this is called for a caster. Mana is filled once, on first
     *         activation; every later reconcile leaves the current value alone (capped to the new
     *         maximum by the caller), so a reload is not free healing.
     */
    public boolean claimManaInitialisation() {
        if (manaInitialised) {
            return false;
        }
        manaInitialised = true;
        return true;
    }

    // --- cooldowns ----------------------------------------------------------------------------

    /** @return the exact owned goal/attribute/path tracker for this managed caster (R03). */
    public OwnedChanges owned() {
        return owned;
    }

    /** True when the installed plan is semantically equal to {@code plan} (ignoring catalog generation). */
    public boolean matchesPlan(AssignmentPlan plan) {
        AssignmentPlan current = owned.installedPlan();
        return current != null && current.semanticallyEquals(plan);
    }

    public int lastKnownAdapterLevel() { return lastKnownAdapterLevel; }
    public void setLastKnownAdapterLevel(int level) { this.lastKnownAdapterLevel = level; }

    public ResourceLocation lastKnownProfession() { return lastKnownProfession; }
    public int lastKnownVillageId() { return lastKnownVillageId; }
    public boolean lastKnownGuardState() { return lastKnownGuardState; }
    public boolean hasTrackedResidentSnapshot() { return trackedResidentSnapshot; }

    public void updateResidentSnapshot(ResourceLocation profession, int villageId, boolean isGuard) {
        this.lastKnownProfession = profession;
        this.lastKnownVillageId = villageId;
        this.lastKnownGuardState = isGuard;
        this.trackedResidentSnapshot = true;
    }

    public int stationaryTicks() { return stationaryTicks; }
    public void updateStationary(double horizVelSqr) {
        if (horizVelSqr <= 0.0025D) {
            stationaryTicks = Math.min(20, stationaryTicks + 1);
        } else {
            stationaryTicks = 0;
        }
    }

    public long lastSafetyBlockTick() { return lastSafetyBlockTick; }
    public void recordSafetyBlock(long now) { this.lastSafetyBlockTick = now; }

    public void recordRecentAttacker(UUID attackerUuid, long now, boolean fromPlayer) {
        this.lastThreatAttackerUuid = attackerUuid;
        this.lastThreatAttackerTick = now;
        if (fromPlayer) {
            this.lastPlayerInjuryTick = now;
        }
    }

    public UUID recentAttackerUuid(long now, long maxAgeTicks) {
        if (lastThreatAttackerUuid == null || (now - lastThreatAttackerTick) > maxAgeTicks) {
            return null;
        }
        return lastThreatAttackerUuid;
    }

    public boolean wasRecentlyHurtByPlayer(long now, long windowTicks) {
        return lastPlayerInjuryTick > Long.MIN_VALUE && (now - lastPlayerInjuryTick) <= windowTicks;
    }

    /**
     * Hydrate live in-memory deadlines from durable {@link FieldRecords.EconomyRecord} on join/activation
     * so unloading or swapping schools can never clear scarcity (A10 / R08).
     */
    public void hydrateFromEconomy(Mob mob) {
        if (mob == null || !(mob.level() instanceof ServerLevel sl)) {
            return;
        }
        FieldRecords records = FieldRecords.get(sl);
        if (records == null) {
            return;
        }
        FieldRecords.EconomyRecord econ = records.peekEconomy(mob.getUUID());
        if (econ == null) {
            return;
        }
        long now = gameTime(mob);
        if (econ.initialized()) {
            this.manaInitialised = true;
        }
        long sharedRem = econ.sharedRecoveryRemaining(now);
        if (sharedRem > 0L) {
            this.sharedCastReadyAtGameTime = Math.max(this.sharedCastReadyAtGameTime,
                    saturatingAdd(now, sharedRem));
        }
        for (Map.Entry<ResourceLocation, Long> e : econ.spellDeadlinesSnapshot().entrySet()) {
            if (e.getValue() > now) {
                this.readyAtGameTime.merge(e.getKey(), e.getValue(), Math::max);
            }
        }
        for (String latched : econ.latchedPhasesSnapshot()) {
            latchPhase(latched);
        }
    }

    /**
     * Persist a spell cooldown deadline into both in-memory state and durable {@link FieldRecords} (R08).
     * Never drops deadlines for spells absent from a temporary school swap (A10).
     */
    public boolean startDurableCooldown(Mob mob, ResourceLocation canonicalSpell, long cooldownTicks) {
        long now = gameTime(mob);
        if (mob != null && mob.level() instanceof ServerLevel sl) {
            FieldRecords records = FieldRecords.get(sl);
            if (records != null && !records.isReadOnly()) {
                FieldRecords.EconomyRecord econ = records.getOrCreateEconomy(mob.getUUID());
                if (!econ.startSpellCooldown(canonicalSpell, now, cooldownTicks)) {
                    return false; // true 256-entry saturation
                }
                records.markModified();
            }
        }
        startCooldownAt(canonicalSpell, saturatingAdd(now, Math.max(0L, cooldownTicks)));
        return true;
    }

    /**
     * Overworld monotonic game time (R08), falling back to {@code mob.level().getGameTime()} when no
     * server is attached (unit tests).
     */
    public static long gameTime(Mob mob) {
        if (mob.level() instanceof ServerLevel sl && sl.getServer() != null && sl.getServer().overworld() != null) {
            return sl.getServer().overworld().getGameTime();
        }
        return mob.level().getGameTime();
    }

    /** @return ticks until {@code spell} comes off cooldown, or 0 if it is ready. */
    public long cooldownRemaining(ResourceLocation spell, long now) {
        Long readyAt = readyAtGameTime.get(spell);
        return readyAt == null ? 0L : Math.max(0L, readyAt - now);
    }

    /** As {@link #cooldownRemaining(ResourceLocation, long)}, read against {@code mob}'s own clock. */
    public long cooldownRemaining(ResourceLocation spell, Mob mob) {
        return cooldownRemaining(spell, gameTime(mob));
    }

    /**
     * Start {@code spell}'s cooldown, now, for {@code cooldownTicks}.
     *
     * <p>Saturating rather than wrapping: {@code CooldownResolver} is allowed to answer
     * {@link Integer#MAX_VALUE} for an authored cooldown that is effectively "never again", and that
     * has to stay "never again" rather than overflowing the deadline into the past (MN-017).
     */
    public void startCooldown(Mob mob, ResourceLocation spell, long cooldownTicks) {
        startCooldownAt(spell, saturatingAdd(gameTime(mob), Math.max(0L, cooldownTicks)));
    }

    /** Record an absolute game-time deadline. Never shortens a deadline that is already later. */
    public void startCooldownAt(ResourceLocation spell, long readyAtGameTime) {
        this.readyAtGameTime.merge(spell, readyAtGameTime, Math::max);
    }

    // --- shared per-caster recovery floor (0.9.4 F-01) -----------------------------------------

    /** @return ticks until the shared per-caster recovery floor expires, or 0 if ready. */
    public long sharedRecoveryRemaining(long now) {
        return Math.max(0L, sharedCastReadyAtGameTime - now);
    }

    public long sharedRecoveryRemaining(Mob mob) {
        return sharedRecoveryRemaining(gameTime(mob));
    }

    /** Commit the optional per-caster shared recovery floor to memory and durable economy. */
    public void startSharedRecovery(Mob mob, long durationTicks) {
        if (durationTicks <= 0L) {
            return;
        }
        long now = gameTime(mob);
        this.sharedCastReadyAtGameTime = Math.max(this.sharedCastReadyAtGameTime,
                saturatingAdd(now, durationTicks));
        if (mob != null && mob.level() instanceof ServerLevel sl) {
            FieldRecords records = FieldRecords.get(sl);
            if (records != null && !records.isReadOnly()) {
                records.getOrCreateEconomy(mob.getUUID()).startSharedRecovery(now, durationTicks);
                records.markModified();
            }
        }
    }

    public void clearSharedRecovery() {
        this.sharedCastReadyAtGameTime = 0L;
        if (actorUuid != null) {
            com.otectus.magicnpcs.core.runtime.ServerContext ctx =
                    com.otectus.magicnpcs.core.runtime.ServerContext.current();
            if (ctx != null && ctx.server() != null) {
                FieldRecords records = FieldRecords.get(ctx.server());
                if (records != null && !records.isReadOnly()) {
                    FieldRecords.EconomyRecord econ = records.peekEconomy(actorUuid);
                    if (econ != null) {
                        econ.clearSharedRecovery();
                        records.markModified();
                    }
                }
            }
        }
    }

    // --- per-spell runtime-exception backoff isolation (0.9.4 A3) ------------------------------

    /** Record a spell hook exception and apply bounded exponential backoff (40t..600t) to that spell only. */
    public long recordSpellError(ResourceLocation canonicalSpell, long now) {
        if (canonicalSpell == null) {
            return 0L;
        }
        if (spellErrorCounts.size() >= MAX_TRACKED_ERROR_SPELLS && !spellErrorCounts.containsKey(canonicalSpell)) {
            spellErrorBackoffUntil.entrySet().removeIf(e -> e.getValue() <= now);
            spellErrorCounts.keySet().retainAll(spellErrorBackoffUntil.keySet());
            if (spellErrorCounts.size() >= MAX_TRACKED_ERROR_SPELLS) {
                return BASE_ERROR_BACKOFF_TICKS;
            }
        }
        int strikes = Math.min(10, spellErrorCounts.getOrDefault(canonicalSpell, 0) + 1);
        spellErrorCounts.put(canonicalSpell, strikes);
        long shift = Math.min(4, strikes - 1);
        long backoff = Math.min(MAX_ERROR_BACKOFF_TICKS, BASE_ERROR_BACKOFF_TICKS << shift);
        spellErrorBackoffUntil.merge(canonicalSpell, saturatingAdd(now, backoff), Math::max);
        return backoff;
    }

    public void clearSpellError(ResourceLocation canonicalSpell) {
        if (canonicalSpell != null) {
            spellErrorCounts.remove(canonicalSpell);
            spellErrorBackoffUntil.remove(canonicalSpell);
        }
    }

    public long spellErrorBackoffRemaining(ResourceLocation canonicalSpell, long now) {
        if (canonicalSpell == null) {
            return 0L;
        }
        Long until = spellErrorBackoffUntil.get(canonicalSpell);
        return until == null ? 0L : Math.max(0L, until - now);
    }

    public int spellErrorCount(ResourceLocation canonicalSpell) {
        return canonicalSpell == null ? 0 : spellErrorCounts.getOrDefault(canonicalSpell, 0);
    }

    public String activePhaseId() { return activePhaseId; }

    public void setActivePhaseId(String phaseId) {
        this.activePhaseId = phaseId;
    }

    public java.util.Set<String> latchedPhases() {
        return java.util.Collections.unmodifiableSet(latchedPhases);
    }

    public void latchPhase(String phaseId) {
        if (phaseId != null && !phaseId.isEmpty() && latchedPhases.size() < 32) {
            latchedPhases.add(phaseId);
        }
    }

    /** Latch {@code phaseId} both in memory and durably in {@link FieldRecords.EconomyRecord}. */
    public void latchDurablePhase(Mob mob, String phaseId) {
        if (phaseId == null || phaseId.isEmpty()) {
            return;
        }
        boolean added = latchedPhases.size() < 32 && latchedPhases.add(phaseId);
        if (mob != null && mob.level() instanceof ServerLevel sl) {
            FieldRecords records = FieldRecords.get(sl);
            if (records != null && !records.isReadOnly()) {
                FieldRecords.EconomyRecord econ = records.getOrCreateEconomy(mob.getUUID());
                if (econ.addLatchedPhase(phaseId) || added) {
                    econ.touch(gameTime(mob));
                    records.markModified();
                }
            }
        }
    }

    public void clearLatchedPhases() {
        latchedPhases.clear();
    }

    /** Clear {@code once} latches both in memory and durably in {@link FieldRecords.EconomyRecord}. */
    public void clearDurableLatchedPhases(Mob mob) {
        latchedPhases.clear();
        if (mob != null && mob.level() instanceof ServerLevel sl) {
            FieldRecords records = FieldRecords.get(sl);
            if (records != null && !records.isReadOnly()) {
                FieldRecords.EconomyRecord econ = records.peekEconomy(mob.getUUID());
                if (econ != null && econ.clearLatchedPhases()) {
                    records.markModified();
                }
            }
        }
    }

    public void retainPhases(java.util.Set<String> validPhaseIds) {
        if (validPhaseIds == null || validPhaseIds.isEmpty()) {
            activePhaseId = null;
            latchedPhases.clear();
            return;
        }
        if (activePhaseId != null && !validPhaseIds.contains(activePhaseId)) {
            activePhaseId = null;
        }
        latchedPhases.retainAll(validPhaseIds);
    }

    public void retainDurableLatchedPhases(Mob mob, java.util.Set<String> validPhaseIds) {
        retainPhases(validPhaseIds);
        if (mob != null && mob.level() instanceof ServerLevel sl) {
            FieldRecords records = FieldRecords.get(sl);
            if (records != null && !records.isReadOnly()) {
                FieldRecords.EconomyRecord econ = records.peekEconomy(mob.getUUID());
                if (econ != null && econ.retainLatchedPhases(validPhaseIds)) {
                    records.markModified();
                }
            }
        }
    }

    public void invalidateLineOfFireCache() {
        this.cachedLofTick = Long.MIN_VALUE;
        this.cachedLofScan = null;
    }

    // --- same-tick LineOfFire scan cache (0.9.4 A3) --------------------------------------------

    public LineOfFire.Scan getCachedLineOfFire(long gameTick, UUID targetUuid,
                                               double cx, double cy, double cz,
                                               double tx, double ty, double tz,
                                               double radius, LineOfFire.Geometry geometry) {
        if (cachedLofScan == null || cachedLofTick != gameTick || targetUuid == null
                || !targetUuid.equals(cachedLofTargetUuid)) {
            return null;
        }
        if (Double.compare(cx, cachedLofCx) != 0 || Double.compare(cy, cachedLofCy) != 0
                || Double.compare(cz, cachedLofCz) != 0
                || Double.compare(tx, cachedLofTx) != 0 || Double.compare(ty, cachedLofTy) != 0
                || Double.compare(tz, cachedLofTz) != 0) {
            return null;
        }
        if (radius > cachedLofRadius + 1e-6D) {
            return null;
        }
        if (cachedLofGeometry != geometry && cachedLofGeometry != LineOfFire.Geometry.CORRIDOR) {
            return null;
        }
        return cachedLofScan;
    }

    public void putCachedLineOfFire(long gameTick, UUID targetUuid,
                                    double cx, double cy, double cz,
                                    double tx, double ty, double tz,
                                    double radius, LineOfFire.Geometry geometry,
                                    LineOfFire.Scan scan) {
        this.cachedLofTick = gameTick;
        this.cachedLofTargetUuid = targetUuid;
        this.cachedLofCx = cx;
        this.cachedLofCy = cy;
        this.cachedLofCz = cz;
        this.cachedLofTx = tx;
        this.cachedLofTy = ty;
        this.cachedLofTz = tz;
        this.cachedLofRadius = radius;
        this.cachedLofGeometry = geometry;
        this.cachedLofScan = scan;
    }

    /** Forget {@code spell}'s cooldown entirely. */
    public void clearCooldown(ResourceLocation spell) {
        readyAtGameTime.remove(spell);
        if (actorUuid != null && spell != null) {
            com.otectus.magicnpcs.core.runtime.ServerContext ctx =
                    com.otectus.magicnpcs.core.runtime.ServerContext.current();
            if (ctx != null && ctx.server() != null) {
                FieldRecords records = FieldRecords.get(ctx.server());
                if (records != null && !records.isReadOnly()) {
                    FieldRecords.EconomyRecord econ = records.peekEconomy(actorUuid);
                    if (econ != null) {
                        econ.clearSpellCooldown(spell);
                        records.markModified();
                    }
                }
            }
        }
    }

    /**
     * Rewrite every cooldown key through {@code canonical}, merging entries that collapse onto the
     * same spell.
     *
     * <p>The merge keeps the <b>longest</b> remaining deadline. An alias and its canonical form are one
     * spell, so the caster owes the longer of the two rests; taking the shorter would let an author
     * shorten a cooldown simply by spelling the id a second way (MN-005).
     */
    public void normalizeCooldownKeys(java.util.function.UnaryOperator<ResourceLocation> canonical) {
        Map<ResourceLocation, Long> merged = new HashMap<>(readyAtGameTime.size());
        readyAtGameTime.forEach((spell, readyAt) -> {
            ResourceLocation key = canonical.apply(spell);
            merged.merge(key == null ? spell : key, readyAt, Math::max);
        });
        readyAtGameTime.clear();
        readyAtGameTime.putAll(merged);
    }

    /**
     * Drop cooldowns for spells the new loadout no longer contains, and keep the rest.
     *
     * <p>Preserving a still-present spell's cooldown across a loadout change is the whole point: an
     * author retuning a datapack mid-fight should not hand every caster a free volley.
     *
     * <p>{@code stillPresent} must hold canonical ids, for the same reason the map does: a raw alias
     * would not match its own canonical key and the cooldown would be dropped as if the spell had been
     * removed from the loadout.
     */
    public void retainCooldownsFor(java.util.Set<ResourceLocation> stillPresent) {
        readyAtGameTime.keySet().retainAll(stillPresent);
    }

    /** Add without wrapping: a deliberately enormous cooldown must stay enormous, not go negative. */
    private static long saturatingAdd(long a, long b) {
        long sum = a + b;
        return ((a ^ sum) & (b ^ sum)) < 0 ? Long.MAX_VALUE : sum;
    }

    // --- decision cadence ---------------------------------------------------------------------

    public int nextDecisionTick() {
        return nextDecisionTick;
    }

    public boolean idleScheduled() {
        return idleScheduled;
    }

    public void scheduleDecision(int at, boolean fromIdleCadence) {
        this.nextDecisionTick = at;
        this.idleScheduled = fromIdleCadence;
    }

    public void pullDecisionForward(int at) {
        this.nextDecisionTick = Math.min(this.nextDecisionTick, at);
        this.idleScheduled = false;
    }

    // --- goal heartbeat -------------------------------------------------------------------------

    /**
     * Stamp {@code now} as the last tick on which the injected casting goal was evaluated or ticked
     * by the mob's {@code GoalSelector}.
     *
     * <p>Lives on the state rather than on the goal for the same reason {@link #nextDecisionTick()}
     * does: a {@code /reload} removes and recreates the goal, and a heartbeat that reset with it
     * would report every reconciled caster as never evaluated.
     */
    public void heartbeat(int now) {
        this.lastGoalHeartbeat = now;
    }

    /**
     * @return ticks since the casting goal was last evaluated or ticked, or
     *         {@link Integer#MAX_VALUE} if it never has been. A large and growing age means the
     *         mob's AI is not running the vanilla goal selector at all.
     */
    public int goalHeartbeatAge(int now) {
        if (lastGoalHeartbeat == Integer.MIN_VALUE) {
            return Integer.MAX_VALUE;
        }
        return Math.max(0, now - lastGoalHeartbeat);
    }

    // --- native attack lease ------------------------------------------------------------------

    /** @return true while this caster is holding the mob's own attack goals inert. */
    public boolean nativeAttackSuppressed() {
        return nativeAttackSuppressed;
    }

    public void setNativeAttackSuppressed(boolean suppressed) {
        this.nativeAttackSuppressed = suppressed;
    }

    // --- live cast --------------------------------------------------------------------------------

    /**
     * @return true while this caster is part-way through a spell.
     *
     *         <p>Published here, rather than read off the cast session, so the caster-movement goal
     *         can stay vanilla-only: {@code core/} imports no Iron's types, and a movement goal that
     *         had to ask {@code MobCastSession} directly would break that. The session sets and
     *         clears it; a channelling caster must stand still, because it re-aims at its target
     *         every tick and strafing through a channel would spoil the aim it just took.
     */
    public boolean channelling() {
        return channelling;
    }

    public void setChannelling(boolean channelling) {
        this.channelling = channelling;
    }

    // --- villager self-defence lease ------------------------------------------------------------

    /**
     * @return true while the {@code HurtByTargetGoal} on this villager is one <em>we</em> added.
     *
     *         <p>0.6.1 added the goal and never tracked it, so turning
     *         {@code schools.villagers.selfDefense} off or clearing a villager's school left it
     *         retaliating for the rest of its life. Tracking it also means we never remove a goal
     *         another mod put there.
     */
    public boolean selfDefenseGranted() {
        return selfDefenseGranted;
    }

    public void setSelfDefenseGranted(boolean granted) {
        this.selfDefenseGranted = granted;
    }

    // --- GameTest hold ---------------------------------------------------------------------------

    /**
     * Take this mob out of reconciliation: a GameTest installed its casting goal by hand and owns it.
     *
     * <p>Through 0.9.1 such tests were at the mercy of every other test in their batch. A test that
     * changed a config value triggered a config reload, which queued every loaded mob for
     * reconciliation, and the reconciler correctly removed every casting goal the catalog did not
     * back - including the ones other tests had just installed, mid-channel. Never set outside
     * GameTests.
     */
    public void holdForTest() {
        this.heldForTest = true;
    }

    /** @return true when a GameTest owns this mob's casting goal and reconciliation must not touch it. */
    public boolean heldForTest() {
        return heldForTest;
    }

    // --- last outcome -------------------------------------------------------------------------

    /** The last reconcile decision, so {@code /magicnpcs why} can report a failure truthfully. */
    public ReconcileResult lastResult() {
        return lastResult;
    }

    public void recordResult(ReconcileResult result) {
        this.lastResult = result;
    }
}
