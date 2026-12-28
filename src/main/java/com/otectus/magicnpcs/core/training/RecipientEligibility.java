package com.otectus.magicnpcs.core.training;

import com.otectus.magicnpcs.config.MagicNpcsConfig;
import com.otectus.magicnpcs.core.adapter.NpcAdapter;
import com.otectus.magicnpcs.core.adapter.NpcAdapters;
import com.otectus.magicnpcs.core.assignment.ActorPolicy;
import com.otectus.magicnpcs.core.assignment.HostPolicyHooks;
import com.otectus.magicnpcs.core.caster.ActionLease;
import com.otectus.magicnpcs.core.caster.ManagedCasterState;
import com.otectus.magicnpcs.core.persistence.FieldRecords;
import com.otectus.magicnpcs.core.runtime.ServerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.scores.Team;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Authoritative recipient eligibility, hard vetoes, bounded scanning, and priority ranking for
 * practical field care AND beneficial ally spells (§6 R07, §7 R05, §12 R09).
 *
 * <p>A non-enemy alone NEVER suffices: every non-self recipient requires explicit positive evidence
 * (opted-in survival player, same scoreboard team, recruit owner/co-recruit of present owner, MCA
 * village/family/friend link, or two exact vanilla villagers within 6 blocks of the same loaded bell).
 */
public final class RecipientEligibility {

    /** Hard cap on local living entities inspected in one aid scan (§12 R09). */
    public static final int MAX_LOCAL_CANDIDATES = 65;

    /** Maximum eligible recipients kept for ranking after distance pre-filter (§12 R09). */
    public static final int MAX_RANKED_RECIPIENTS = 16;

    /** Maximum AABB radius for aid scans (§12 R09). */
    public static final double MAX_SCAN_RADIUS = 12.0D;

    /** Vanilla village bell pairing range (§6 R07). */
    public static final double BELL_RANGE = 6.0D;
    private static final double BELL_RANGE_SQR = BELL_RANGE * BELL_RANGE;

    /** Cache vanilla bell pairing checks for up to 20 ticks per helper/candidate pair (§12 R09). */
    private static final long BELL_CACHE_TICKS = 20L;

    private record BellPairKey(UUID a, UUID b) {
        static BellPairKey of(UUID u1, UUID u2) {
            return u1.compareTo(u2) <= 0 ? new BellPairKey(u1, u2) : new BellPairKey(u2, u1);
        }
    }

    private record CachedBell(BlockPos bellPos, long expiresAt) {}

    private static final Map<BellPairKey, CachedBell> BELL_CACHE = new HashMap<>();

    private RecipientEligibility() {}

    /** Clear bell cache on server stop. */
    public static void clearCaches() {
        BELL_CACHE.clear();
    }

    public enum CareKind {
        HEAL_PRACTICAL,
        EXTINGUISH_PRACTICAL,
        ALLY_HEAL_SPELL,
        ALLY_BUFF_SPELL
    }

    /** Result of a bounded aid search, distinguishing no match from candidate-cap saturation. */
    public record ScanResult(LivingEntity best, boolean saturated) {
        public static final ScanResult NONE = new ScanResult(null, false);
        public static final ScanResult SATURATED = new ScanResult(null, true);
    }

    /**
     * Evaluate hard vetoes and positive eligibility for one specific {@code candidate} (§6 R07).
     * Never loads chunks, never creates MCA memories, never writes entity NBT.
     */
    public static boolean isEligibleRecipient(Mob helper, LivingEntity candidate, CareKind kind,
                                              boolean allowSelf) {
        if (helper == null || candidate == null || !(helper.level() instanceof ServerLevel sl)) {
            return false;
        }
        if (!helper.isAlive() || helper.isRemoved() || !candidate.isAlive() || candidate.isRemoved()
                || candidate.isDeadOrDying() || candidate.level() != helper.level()) {
            return false;
        }
        if (candidate == helper) {
            if (!allowSelf) {
                return false;
            }
            if ((kind == CareKind.HEAL_PRACTICAL || kind == CareKind.ALLY_HEAL_SPELL)
                    && candidate.isInvertedHealAndHarm()) {
                return false; // no undead / healing reversal
            }
            return true;
        }

        // --- 1. Hard vetoes FIRST (§6) ---
        if (candidate instanceof ServerPlayer sp && (sp.isSpectator() || !sp.isAlive())) {
            return false;
        }
        if (candidate instanceof Enemy) {
            return false;
        }
        if (helper.getTarget() == candidate) {
            return false;
        }
        if (candidate instanceof Mob otherMob && otherMob.getTarget() == helper) {
            return false; // hostile currently targeting the helper
        }
        if (candidate.isInvulnerable()) {
            return false; // invulnerable decoy / test dummy
        }
        if ((kind == CareKind.HEAL_PRACTICAL || kind == CareKind.ALLY_HEAL_SPELL)
                && candidate.isInvertedHealAndHarm()) {
            return false; // undead / healing reversal
        }
        // Mob Compatibility proxy & surrender vetoes
        Optional<HostPolicyHooks.MobCompatHook> mobCompat = HostPolicyHooks.mobCompat();
        if (mobCompat.isPresent()) {
            if (mobCompat.get().isProxy(candidate)
                    || mobCompat.get().isSurrendered(candidate)
                    || mobCompat.get().isCalmlySurrendered(candidate)) {
                return false;
            }
        }
        // Crime custody/restraint veto
        MinecraftServer server = sl.getServer();
        Optional<HostPolicyHooks.CrimeHook> crime = HostPolicyHooks.crime();
        if (crime.isPresent() && server != null) {
            if (crime.get().isQuarantined() || crime.get().isInCustodyOrRestrained(server, candidate.getUUID())) {
                return false;
            }
        }

        // Child rule (§6): wounded children may receive consensual village first aid / healing, NEVER a combat buff!
        if (kind == CareKind.ALLY_BUFF_SPELL && isChildEntity(candidate)) {
            return false;
        }

        // Host adapter refusal: if helper would attack candidate, or candidate is hostile to helper.
        NpcAdapter adapter = NpcAdapters.resolve(helper);
        if (adapter.tracksAllies() && adapter.canCastAt(helper, candidate) && !adapter.isAlly(helper, candidate)) {
            // Note: for Recruits, shouldAttack==true means hostile -> veto!
            if (ActorPolicy.classify(helper) == ActorPolicy.SubjectClass.RECRUIT) {
                return false;
            }
        }
        if (kind == CareKind.ALLY_BUFF_SPELL) {
            // §7 R05: for ally Haste require a real combat target on the recipient.
            if (!(candidate instanceof Mob cm) || cm.getTarget() == null || !cm.getTarget().isAlive()) {
                return false;
            }
        }

        // --- 2. Positive evidence required (§6) ---
        FieldRecords records = FieldRecords.get(sl);
        if (candidate instanceof ServerPlayer sp) {
            // Signed-in survival player who explicitly opted in via Accept help (default false!).
            if (sp.isCreative() || sp.isSpectator()) {
                // Note: survival player only per §6; allow adventure too since non-creative/non-spectator.
                return false;
            }
            FieldRecords.PlayerRecord pr = records == null ? null : records.peekPlayer(sp.getUUID());
            if (pr == null || !pr.acceptHelp()) {
                return false;
            }
            return hasPositivePlayerBond(sl, helper, sp, adapter);
        }

        return hasPositiveNpcBond(sl, helper, candidate, adapter);
    }

    private static boolean hasPositivePlayerBond(ServerLevel sl, Mob helper, ServerPlayer sp, NpcAdapter adapter) {
        // Same non-null scoreboard team
        Team helperTeam = helper.getTeam();
        if (helperTeam != null && helperTeam.equals(sp.getTeam())) {
            return true;
        }
        // Recruit's verified live owner
        Optional<UUID> ownerId = adapter.ownerId(helper);
        if (ownerId.isPresent() && ownerId.get().equals(sp.getUUID())) {
            return true;
        }
        // MCA resident: spouse, direct parent/child, or friend (hearts >= F)
        if (ActorPolicy.classify(helper) == ActorPolicy.SubjectClass.MCA_RESIDENT) {
            HostPolicyHooks.McaHook mca = HostPolicyHooks.mca().orElse(null);
            if (mca != null && mca.isOperational() && MagicNpcsConfig.mcaNeighborAid()) {
                if (mca.isImmediateFamily(sl, helper, sp.getUUID())) {
                    return true;
                }
                int hearts = mca.readHeartsReadOnly(helper, sp.getUUID());
                if (hearts >= mca.friendThreshold()) {
                    return true;
                }
            }
            return false;
        }
        // Ordinary vanilla villagers require a shared scoreboard team (checked above) for player aid (§6 R07).
        return false;
    }

    private static boolean hasPositiveNpcBond(ServerLevel sl, Mob helper, LivingEntity candidate, NpcAdapter adapter) {
        // Same non-null scoreboard team
        Team helperTeam = helper.getTeam();
        if (helperTeam != null && helperTeam.equals(candidate.getTeam())) {
            return true;
        }
        // Two recruits sharing the same PRESENT live owner
        if (ActorPolicy.classify(helper) == ActorPolicy.SubjectClass.RECRUIT
                && candidate instanceof Mob candMob
                && ActorPolicy.classify(candMob) == ActorPolicy.SubjectClass.RECRUIT) {
            Optional<UUID> ownerA = adapter.ownerId(helper);
            Optional<UUID> ownerB = NpcAdapters.resolve(candMob).ownerId(candMob);
            if (ownerA.isPresent() && ownerA.equals(ownerB) && sl.getServer().getPlayerList().getPlayer(ownerA.get()) != null) {
                return true;
            }
        }
        // MCA relationships (§8 R11): same level & same home village ID, OR immediate family
        if (ActorPolicy.classify(helper) == ActorPolicy.SubjectClass.MCA_RESIDENT) {
            HostPolicyHooks.McaHook mca = HostPolicyHooks.mca().orElse(null);
            if (mca != null && mca.isOperational() && MagicNpcsConfig.mcaNeighborAid()) {
                if (mca.areSameVillageResidents(helper, candidate)) {
                    return true;
                }
                if (mca.isImmediateFamily(sl, helper, candidate.getUUID())) {
                    return true;
                }
            }
            return false;
        }
        // Two exact vanilla Villagers within 6 blocks of the same loaded bell (cached 20 ticks, §6 & §12)
        if (helper.getClass() == Villager.class && candidate.getClass() == Villager.class) {
            return shareLoadedBell(sl, helper, candidate);
        }
        return false;
    }

    /**
     * Check whether two exact vanilla villagers are both within 6 blocks of the same loaded bell,
     * caching the nearest verified bell for up to 20 ticks and revalidating the block on use (§12 R09).
     */
    public static boolean shareLoadedBell(ServerLevel level, Mob helper, LivingEntity candidate) {
        long now = level.getGameTime();
        BellPairKey key = BellPairKey.of(helper.getUUID(), candidate.getUUID());
        CachedBell cached = BELL_CACHE.get(key);
        if (cached != null && now < cached.expiresAt()) {
            if (cached.bellPos() == null) {
                return false;
            }
            if (isBellValidForBoth(level, cached.bellPos(), helper, candidate)) {
                return true;
            }
        }
        if (BELL_CACHE.size() > 512) {
            BELL_CACHE.clear();
        }
        // Bounded loaded POI lookup (nearest to helper, then blockPos order) — no chunk loads!
        BlockPos chosen = level.getPoiManager()
                .findAll(h -> h.is(PoiTypes.MEETING), p -> level.isLoaded(p) && level.getBlockState(p).is(Blocks.BELL),
                        helper.blockPosition(), (int) Math.ceil(BELL_RANGE), PoiManager.Occupancy.ANY)
                .filter(p -> isBellValidForBoth(level, p, helper, candidate))
                .min(Comparator.comparingDouble((BlockPos p) -> p.distToCenterSqr(helper.position()))
                        .thenComparingInt(BlockPos::getX)
                        .thenComparingInt(BlockPos::getY)
                        .thenComparingInt(BlockPos::getZ))
                .orElse(null);
        BELL_CACHE.put(key, new CachedBell(chosen, now + BELL_CACHE_TICKS));
        return chosen != null;
    }

    private static boolean isBellValidForBoth(ServerLevel level, BlockPos pos, Mob helper, LivingEntity cand) {
        if (!level.isLoaded(pos) || !level.getBlockState(pos).is(Blocks.BELL)) {
            return false;
        }
        return pos.distToCenterSqr(helper.position()) <= BELL_RANGE_SQR
                && pos.distToCenterSqr(cand.position()) <= BELL_RANGE_SQR;
    }

    /**
     * Bounded local aid search matching §6 & §12 R09:
     * - Consumes 1 unit of {@code performance.aidScansPerTick};
     * - 12-block max AABB intersected with {@code maxRange};
     * - Retrieves at most 65 local living candidates (overflow -> returns {@link ScanResult#SATURATED});
     * - Keeps nearest 16 eligible recipients;
     * - Ranks by urgency (fire or ascending HP ratio), MCA household, squared distance, UUID ascending.
     */
    public static ScanResult findBestRecipient(Mob helper, CareKind kind, double minRange, double maxRange,
                                               double healthThreshold, boolean allowSelf,
                                               boolean requirePursuer, boolean checkRecipientCareCooldown,
                                               ActionLease.EffectFamily claimFamily) {
        return findBestRecipient(helper, kind, minRange, maxRange, healthThreshold, 0.0D,
                allowSelf, requirePursuer, checkRecipientCareCooldown, claimFamily);
    }

    /**
     * Variant supporting a co-resident-only threshold bonus (e.g. MCA completed infirmary +0.10
     * capped at 1.0 when both helper and patient share the same home village, §8 R11).
     */
    public static ScanResult findBestRecipient(Mob helper, CareKind kind, double minRange, double maxRange,
                                               double healthThreshold, double coResidentBonusThreshold,
                                               boolean allowSelf, boolean requirePursuer,
                                               boolean checkRecipientCareCooldown,
                                               ActionLease.EffectFamily claimFamily) {
        if (!(helper.level() instanceof ServerLevel sl)) {
            return ScanResult.NONE;
        }
        ServerContext ctx = ServerContext.current();
        if (ctx != null && !ctx.tryConsumeAidScanBudget(MagicNpcsConfig.aidScansPerTick())) {
            return ScanResult.SATURATED;
        }

        double scanRadius = Math.min(MAX_SCAN_RADIUS, Math.max(1.0D, maxRange));
        double minRangeSqr = Math.max(0.0D, minRange) * Math.max(0.0D, minRange);
        double maxRangeSqr = maxRange * maxRange;
        long now = ManagedCasterState.gameTime(helper);
        FieldRecords records = FieldRecords.get(sl);
        HostPolicyHooks.McaHook mca = HostPolicyHooks.mca().orElse(null);
        boolean isMcaHelper = mca != null && mca.isOperational()
                && ActorPolicy.classify(helper) == ActorPolicy.SubjectClass.MCA_RESIDENT;

        AABB box = helper.getBoundingBox().inflate(scanRadius);
        List<LivingEntity> local = sl.getEntitiesOfClass(LivingEntity.class, box, LivingEntity::isAlive);
        if (local.size() > MAX_LOCAL_CANDIDATES) {
            return ScanResult.SATURATED;
        }

        List<LivingEntity> eligible = new ArrayList<>(Math.min(local.size(), MAX_RANKED_RECIPIENTS));
        for (LivingEntity cand : local) {
            boolean isSelf = cand == helper;
            if (isSelf && !allowSelf) {
                continue;
            }
            if (!isSelf) {
                double d2 = helper.distanceToSqr(cand);
                if (d2 < minRangeSqr || d2 > maxRangeSqr) {
                    continue;
                }
            }
            double effectiveThreshold = healthThreshold;
            if (coResidentBonusThreshold > 0.0D && isMcaHelper && !isSelf
                    && mca.areSameVillageResidents(helper, cand)) {
                effectiveThreshold = Math.min(1.0D, healthThreshold + coResidentBonusThreshold);
            }
            if (!matchesUrgencyCondition(sl, helper, cand, kind, effectiveThreshold, requirePursuer, local)) {
                continue;
            }
            if (checkRecipientCareCooldown && records != null) {
                FieldRecords.EconomyRecord candEcon = records.peekEconomy(cand.getUUID());
                if (candEcon != null && candEcon.recipientCareRemaining(now) > 0L) {
                    continue;
                }
            }
            if (ctx != null && claimFamily != null
                    && ctx.leases().isRecipientClaimed(cand.getUUID(), claimFamily, now)) {
                continue;
            }
            if (!isEligibleRecipient(helper, cand, kind, allowSelf)) {
                continue;
            }
            if (!isSelf && !helper.getSensing().hasLineOfSight(cand)) {
                continue;
            }
            eligible.add(cand);
        }

        if (eligible.isEmpty()) {
            return ScanResult.NONE;
        }

        // Limit planning to nearest 16 eligible recipients before final priority ranking (§12 R09).
        if (eligible.size() > MAX_RANKED_RECIPIENTS) {
            eligible.sort(Comparator.comparingDouble(helper::distanceToSqr));
            eligible = new ArrayList<>(eligible.subList(0, MAX_RANKED_RECIPIENTS));
        }

        eligible.sort((a, b) -> {
            if (kind == CareKind.EXTINGUISH_PRACTICAL) {
                int fireCmp = Boolean.compare(!a.isOnFire(), !b.isOnFire());
                if (fireCmp != 0) return fireCmp;
            } else if (kind != CareKind.ALLY_BUFF_SPELL) {
                double ra = healthRatio(a);
                double rb = healthRatio(b);
                int hpCmp = Double.compare(ra, rb);
                if (hpCmp != 0) return hpCmp;
            }
            if (isMcaHelper) {
                boolean famA = a == helper || mca.isImmediateFamily(sl, helper, a.getUUID());
                boolean famB = b == helper || mca.isImmediateFamily(sl, helper, b.getUUID());
                int famCmp = Boolean.compare(!famA, !famB);
                if (famCmp != 0) return famCmp;
            }
            int distCmp = Double.compare(helper.distanceToSqr(a), helper.distanceToSqr(b));
            if (distCmp != 0) return distCmp;
            return a.getUUID().compareTo(b.getUUID());
        });

        return new ScanResult(eligible.get(0), false);
    }

    private static boolean matchesUrgencyCondition(ServerLevel sl, Mob helper, LivingEntity cand,
                                                   CareKind kind, double threshold,
                                                   boolean requirePursuer, List<LivingEntity> localScan) {
        double maxHp = cand.getMaxHealth();
        if (maxHp <= 0.0D) {
            return false;
        }
        double ratio = cand.getHealth() / maxHp;
        return switch (kind) {
            case HEAL_PRACTICAL -> cand.getHealth() < maxHp && ratio <= threshold
                    && !wasDamagedRecently(cand, 60L);
            case EXTINGUISH_PRACTICAL -> cand.isOnFire()
                    && !cand.isInLava()
                    && !isStandingInFireBlock(cand);
            case ALLY_HEAL_SPELL -> {
                if (cand.getHealth() >= maxHp || ratio > threshold) {
                    yield false;
                }
                // Emergency rescue at <= 25% works even without a pursuer (§6 R07 Helping hand).
                if (!requirePursuer || ratio <= 0.25D) {
                    yield true;
                }
                yield hasLivingHostilePursuer(sl, cand, localScan);
            }
            case ALLY_BUFF_SPELL -> true;
        };
    }

    /** Check whether {@code cand} currently has a living hostile targeting them (bounded local scan only, §6). */
    public static boolean hasLivingHostilePursuer(ServerLevel sl, LivingEntity cand, List<LivingEntity> localScan) {
        // 1. Recent attacker recorded on cand's state (within 60 ticks) if still targeting cand.
        if (cand instanceof Mob cm) {
            ManagedCasterState st = ManagedCasterState.peek(cm);
            if (st != null) {
                UUID attackerId = st.recentAttackerUuid(ManagedCasterState.gameTime(cm), 60L);
                if (attackerId != null && sl.getEntity(attackerId) instanceof Mob attacker
                        && attacker.isAlive() && attacker.getTarget() == cand) {
                    return true;
                }
            }
        }
        LivingEntity lastHurtBy = cand.getLastHurtByMob();
        if (lastHurtBy instanceof Mob attacker && attacker.isAlive() && attacker.getTarget() == cand
                && (cand.tickCount - cand.getLastHurtByMobTimestamp()) <= 60) {
            return true;
        }
        // 2. Hostile already present in the bounded local scan targeting cand (no global threat search!).
        if (localScan != null) {
            for (LivingEntity other : localScan) {
                if (other instanceof Mob m && other instanceof Enemy && m.isAlive() && m.getTarget() == cand) {
                    return true;
                }
            }
        }
        return false;
    }

    public static boolean wasDamagedRecently(LivingEntity entity, long windowTicks) {
        if (entity.hurtTime > 0) {
            return true;
        }
        ServerContext ctx = ServerContext.current();
        if (ctx != null && ctx.wasDamagedWithin(entity.getUUID(), ctx.overworldGameTime(), windowTicks)) {
            return true;
        }
        int lastHurt = entity.getLastHurtByMobTimestamp();
        return lastHurt > 0 && (entity.tickCount - lastHurt) < windowTicks;
    }

    public static boolean isStandingInFireBlock(LivingEntity entity) {
        var state = entity.level().getBlockState(entity.blockPosition());
        return state.is(BlockTags.FIRE)
                || state.is(Blocks.FIRE) || state.is(Blocks.SOUL_FIRE)
                || state.is(Blocks.CAMPFIRE) || state.is(Blocks.SOUL_CAMPFIRE)
                || state.is(Blocks.MAGMA_BLOCK) || state.is(Blocks.LAVA);
    }

    public static boolean isChildEntity(LivingEntity entity) {
        if (entity.isBaby()) {
            return true;
        }
        if (entity instanceof Mob m && ActorPolicy.classify(m) == ActorPolicy.SubjectClass.MCA_RESIDENT) {
            return HostPolicyHooks.mca().map(h -> !h.isVerifiedAdultResident(m)).orElse(true);
        }
        return false;
    }

    public static double healthRatio(LivingEntity entity) {
        double max = entity.getMaxHealth();
        return max > 0.0D ? entity.getHealth() / max : 1.0D;
    }
}
