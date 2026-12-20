package com.otectus.magicnpcs.core.training;

import com.otectus.magicnpcs.MagicNpcs;
import com.otectus.magicnpcs.config.MagicNpcsConfig;
import com.otectus.magicnpcs.core.adapter.NpcAdapters;
import com.otectus.magicnpcs.core.assignment.ActorPolicy;
import com.otectus.magicnpcs.core.assignment.HostPolicyHooks;
import com.otectus.magicnpcs.core.caster.ActionLease;
import com.otectus.magicnpcs.core.caster.ManagedCasterState;
import com.otectus.magicnpcs.core.persistence.FieldRecords;
import com.otectus.magicnpcs.core.runtime.ServerContext;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Autonomous practical field-care service executing {@code dress_wounds} and {@code put_out_flames}
 * for helpers with consumed {@code magicnpcs:field_wrap} supplies (§6 R07, §8 R12, §12 R09).
 *
 * <p>Completely Iron's-free: never touches Iron's {@code MagicData}, never emits spell cast events,
 * never runs concurrently with casting or instruction (enforced by {@link ActionLease}), and never
 * pathfinds to recipients.
 */
public final class FieldCareService {

    /** Stagger interval for checking practical care readiness (§6 R07). */
    public static final int CHECK_STAGGER_TICKS = 20;
    /** Bandaging telegraph duration before effect entry (§6 R07). */
    public static final int BANDAGE_TELL_TICKS = 10;
    /** Shared recipient care cooldown after any successful field care (§6 R07). */
    public static final long RECIPIENT_CARE_COOLDOWN_TICKS = 200L;
    /** Retry backoff when a vanilla heal event cancels with 0 change (§6 R07). */
    public static final long CANCELLED_HEAL_BACKOFF_TICKS = 100L;
    /** Rolling window for MCA neighbor rescue mood reward (§8 R12). */
    public static final long RESCUE_MOOD_WINDOW_TICKS = 24_000L;
    /** Player-injury lookback disqualifying rescue mood (§8 R12). */
    public static final long PLAYER_INJURY_DISQUALIFY_TICKS = 200L;

    private static final Map<UUID, PendingCare> PENDING = new HashMap<>();
    private static final java.util.Set<UUID> LOGGED_THROW_HELPERS = new java.util.HashSet<>();

    private static final class PendingCare {
        final UUID helperUuid;
        final ResourceKey<Level> dimension;
        final UUID recipientUuid;
        final ResourceLocation lessonId;
        final LessonAction action;
        final ActionLease.Token lease;
        final long executeAtTick;
        long lastAdvancedTick;

        PendingCare(UUID helperUuid, ResourceKey<Level> dimension, UUID recipientUuid,
                    ResourceLocation lessonId, LessonAction action, ActionLease.Token lease,
                    long now, long executeAtTick) {
            this.helperUuid = helperUuid;
            this.dimension = dimension;
            this.recipientUuid = recipientUuid;
            this.lessonId = lessonId;
            this.action = action;
            this.lease = lease;
            this.executeAtTick = executeAtTick;
            this.lastAdvancedTick = now;
        }
    }

    private FieldCareService() {}

    public static void clearAll() {
        PENDING.clear();
        LOGGED_THROW_HELPERS.clear();
    }

    public static int pendingCount() {
        return PENDING.size();
    }

    /** Advance pending bandaging tells and run staggered 20-tick scans at server tick END (§12). */
    public static void tick(ServerContext ctx) {
        if (ctx == null || !MagicNpcsConfig.fieldEnabled() || !MagicNpcsConfig.fieldPracticalCare()) {
            cancelAllPending(ctx);
            return;
        }
        MinecraftServer server = ctx.server();
        long now = ctx.overworldGameTime();
        FieldRecords records = FieldRecords.get(server);
        if (records == null) {
            return;
        }

        // 1. Advance active 10-tick bandaging tells (strictly once per tick, never advancing new ones).
        if (!PENDING.isEmpty()) {
            List<PendingCare> snapshot = new ArrayList<>(PENDING.values());
            for (PendingCare care : snapshot) {
                if (care.lastAdvancedTick >= now) {
                    continue;
                }
                care.lastAdvancedTick = now;
                if (!stepPending(ctx, server, records, care, now)) {
                    PENDING.remove(care.helperUuid);
                }
            }
        }

        // 2. Staggered 20-tick scan over loaded mobs that actually have a practical lesson + wraps.
        List<Mob> candidates = ctx.collectStaggeredMobs(CHECK_STAGGER_TICKS, now);
        for (Mob helper : candidates) {
            if (PENDING.containsKey(helper.getUUID())) {
                continue;
            }
            tryStartCare(ctx, records, helper, now);
        }
    }

    private static void cancelAllPending(ServerContext ctx) {
        if (PENDING.isEmpty()) {
            return;
        }
        if (ctx != null) {
            for (PendingCare care : PENDING.values()) {
                ctx.leases().release(care.lease);
            }
        }
        PENDING.clear();
    }

    private static void tryStartCare(ServerContext ctx, FieldRecords records, Mob helper, long now) {
        if (!helper.isAlive() || helper.isRemoved() || helper.isNoAi() || helper.isSleeping()) {
            return;
        }
        if (!(helper.level() instanceof ServerLevel sl)) {
            return;
        }
        FieldRecords.ActorRecord ar = records.peekActor(helper.getUUID());
        if (ar == null || ar.equippedLesson() == null || ar.wrapUses() <= 0) {
            return;
        }
        LessonDefinition def = TrainingCatalog.current().lesson(ar.equippedLesson());
        if (def == null || !def.isPractical()) {
            return;
        }
        if (ctx.leases().isBusy(helper.getUUID(), now)) {
            return;
        }
        // Check action cooldown before scanning.
        FieldRecords.EconomyRecord econ = records.peekEconomy(helper.getUUID());
        if (econ != null && econ.actionCooldownRemaining(def.action().actionId(), now) > 0L) {
            return;
        }
        // Hard actor eligibility & host duty checks (without requiring Iron's!).
        if (!ActorPolicy.checkEligibility(helper, false).allowed()) {
            return;
        }
        if (!NpcAdapters.resolve(helper).canSupportCastNow(helper)) {
            return;
        }
        if (ActorPolicy.classify(helper) == ActorPolicy.SubjectClass.MCA_RESIDENT) {
            boolean blocked = HostPolicyHooks.mca()
                    .map(h -> !h.isOperational() || h.dutyBlocker(helper, false, false) != null)
                    .orElse(true);
            if (blocked) {
                return;
            }
        }

        boolean passiveSelfOnly = NpcAdapters.resolve(helper).isPassiveSelfRescueOnly(helper);
        RecipientEligibility.CareKind careKind = def.action() == LessonAction.PUT_OUT_FLAMES
                ? RecipientEligibility.CareKind.EXTINGUISH_PRACTICAL
                : RecipientEligibility.CareKind.HEAL_PRACTICAL;
        ActionLease.EffectFamily family = def.action() == LessonAction.PUT_OUT_FLAMES
                ? ActionLease.EffectFamily.EXTINGUISH
                : ActionLease.EffectFamily.HEAL;

        LivingEntity target;
        if (passiveSelfOnly) {
            // Passive recruit: self-rescue only (§9 R13).
            target = matchesSelfCare(helper, def) ? helper : null;
        } else {
            RecipientEligibility.ScanResult scan = RecipientEligibility.findBestRecipient(
                    helper, careKind, 0.0D, def.range(), def.effectiveThreshold(), 0.0D,
                    true, false, true, family);
            target = scan.best();
        }
        if (target == null) {
            return;
        }

        ActionLease.Token lease = ctx.leases().tryAcquire(
                helper.getUUID(), ActionLease.OwnerKind.FIELD_CARE, now,
                BANDAGE_TELL_TICKS + 15L, target.getUUID(), family);
        if (lease == null) {
            return;
        }

        // Bandaging tell (no pathfinding, no combat glow).
        if (target != helper) {
            helper.getLookControl().setLookAt(target, 30.0F, 30.0F);
        }
        helper.swing(InteractionHand.MAIN_HAND);
        sl.playSound(null, helper.blockPosition(), SoundEvents.WOOL_STEP, SoundSource.NEUTRAL, 0.35F, 1.1F);

        PENDING.put(helper.getUUID(), new PendingCare(
                helper.getUUID(), sl.dimension(), target.getUUID(),
                def.id(), def.action(), lease, now, now + BANDAGE_TELL_TICKS));
    }

    private static boolean matchesSelfCare(Mob helper, LessonDefinition def) {
        if (!RecipientEligibility.isEligibleRecipient(helper, helper,
                def.action() == LessonAction.PUT_OUT_FLAMES
                        ? RecipientEligibility.CareKind.EXTINGUISH_PRACTICAL
                        : RecipientEligibility.CareKind.HEAL_PRACTICAL, true)) {
            return false;
        }
        if (def.action() == LessonAction.PUT_OUT_FLAMES) {
            return helper.isOnFire() && !helper.isInLava();
        }
        return helper.getHealth() < helper.getMaxHealth()
                && RecipientEligibility.healthRatio(helper) <= def.effectiveThreshold()
                && !RecipientEligibility.wasDamagedRecently(helper, 60L);
    }

    /** @return true if still pending, false when completed or aborted (lease always released). */
    private static boolean stepPending(ServerContext ctx, MinecraftServer server,
                                       FieldRecords records, PendingCare care, long now) {
        ServerLevel sl = server.getLevel(care.dimension);
        if (sl == null) {
            ctx.leases().release(care.lease);
            return false;
        }
        Entity hEnt = sl.getEntity(care.helperUuid);
        Entity rEnt = sl.getEntity(care.recipientUuid);
        if (!(hEnt instanceof Mob helper) || !(rEnt instanceof LivingEntity recipient)
                || !helper.isAlive() || helper.isRemoved() || !recipient.isAlive() || recipient.isRemoved()
                || helper.isNoAi() || helper.isSleeping()) {
            ctx.leases().release(care.lease);
            return false;
        }
        LessonDefinition def = TrainingCatalog.current().lesson(care.lessonId);
        FieldRecords.ActorRecord ar = records.peekActor(helper.getUUID());
        if (def == null || !def.isPractical() || ar == null || ar.wrapUses() <= 0
                || !care.lessonId.equals(ar.equippedLesson())) {
            ctx.leases().release(care.lease);
            return false;
        }
        if (!ActorPolicy.checkEligibility(helper, false).allowed()
                || !NpcAdapters.resolve(helper).canSupportCastNow(helper)) {
            ctx.leases().release(care.lease);
            return false;
        }
        if (ActorPolicy.classify(helper) == ActorPolicy.SubjectClass.MCA_RESIDENT) {
            boolean blocked = HostPolicyHooks.mca()
                    .map(h -> !h.isOperational() || h.dutyBlocker(helper, false, false) != null)
                    .orElse(true);
            if (blocked) {
                ctx.leases().release(care.lease);
                return false;
            }
        }

        if (now < care.executeAtTick) {
            if (recipient != helper) {
                helper.getLookControl().setLookAt(recipient, 30.0F, 30.0F);
            }
            ctx.leases().renew(care.lease, now, 20L);
            return true;
        }

        // --- Effect entry & final revalidation ---
        try {
            if (recipient != helper) {
                double maxR = def.range();
                if (helper.distanceToSqr(recipient) > maxR * maxR || !helper.getSensing().hasLineOfSight(recipient)) {
                    return false;
                }
            }
            RecipientEligibility.CareKind careKind = care.action == LessonAction.PUT_OUT_FLAMES
                    ? RecipientEligibility.CareKind.EXTINGUISH_PRACTICAL
                    : RecipientEligibility.CareKind.HEAL_PRACTICAL;
            if (!RecipientEligibility.isEligibleRecipient(helper, recipient, careKind, true)) {
                return false;
            }
            FieldRecords.EconomyRecord recEcon = records.peekEconomy(recipient.getUUID());
            if (recEcon != null && recEcon.recipientCareRemaining(now) > 0L) {
                return false;
            }
            // Re-verify live urgency condition right at entry (including MCA infirmary co-resident bonus).
            if (care.action == LessonAction.DRESS_WOUNDS) {
                double effectiveThreshold = def.effectiveThreshold();
                if (recipient != helper && ActorPolicy.classify(helper) == ActorPolicy.SubjectClass.MCA_RESIDENT) {
                    boolean infirmaryCoResident = HostPolicyHooks.mca()
                            .map(h -> h.isOperational() && h.homeHasBuilding(helper, "infirmary")
                                    && h.areSameVillageResidents(helper, recipient))
                            .orElse(false);
                    if (infirmaryCoResident) {
                        effectiveThreshold = Math.min(1.0D, effectiveThreshold + 0.10D);
                    }
                }
                if (recipient.getHealth() >= recipient.getMaxHealth()
                        || RecipientEligibility.healthRatio(recipient) > effectiveThreshold
                        || RecipientEligibility.wasDamagedRecently(recipient, 60L)) {
                    return false;
                }
            } else if (care.action == LessonAction.PUT_OUT_FLAMES) {
                if (!recipient.isOnFire() || recipient.isInLava()) {
                    return false;
                }
            }

            // Decrement 1 wrap at effect entry (§6 R07).
            if (records.isReadOnly() || !ar.consumeWrap()) {
                return false;
            }
            records.markModified();

            boolean succeeded = false;
            float beforeHp = recipient.getHealth();
            if (care.action == LessonAction.DRESS_WOUNDS) {
                int amount = def.effectiveAmount();
                // §8 R11: MCA completed infirmary raises nearby practical healing from 4 to 5 HP for co-residents!
                if (recipient != helper && ActorPolicy.classify(helper) == ActorPolicy.SubjectClass.MCA_RESIDENT) {
                    boolean infirmaryCoResident = HostPolicyHooks.mca()
                            .map(h -> h.isOperational() && h.homeHasBuilding(helper, "infirmary")
                                    && h.areSameVillageResidents(helper, recipient))
                            .orElse(false);
                    if (infirmaryCoResident) {
                        amount = Math.min(6, amount + 1);
                    }
                }
                float healReq = Math.min((float) amount, Math.max(0.0F, recipient.getMaxHealth() - beforeHp));
                if (healReq <= 0.0F) {
                    // Refund since nothing to heal.
                    ar.addWraps(1, Integer.MAX_VALUE);
                    records.markModified();
                    return false;
                }
                try {
                    recipient.heal(healReq);
                } catch (RuntimeException ex) {
                    // §6 R07: on unexpected throw after entry, keep debit and log once!
                    if (LOGGED_THROW_HELPERS.add(helper.getUUID())) {
                        MagicNpcs.LOGGER.error("[magicnpcs] Field care heal threw for helper {}: {}",
                                helper.getUUID(), ex.toString(), ex);
                    }
                    return false;
                }
                if (recipient.getHealth() <= beforeHp + 1e-4F) {
                    // §6 R07: normal heal event canceled with 0 change -> restore wrap, wait 100t, no success!
                    ar.addWraps(1, Integer.MAX_VALUE);
                    records.getOrCreateEconomy(helper.getUUID())
                            .startActionCooldown(care.action.actionId(), now, CANCELLED_HEAL_BACKOFF_TICKS);
                    records.markModified();
                    return false;
                }
                succeeded = true;
            } else if (care.action == LessonAction.PUT_OUT_FLAMES) {
                try {
                    recipient.clearFire();
                } catch (RuntimeException ex) {
                    if (LOGGED_THROW_HELPERS.add(helper.getUUID())) {
                        MagicNpcs.LOGGER.error("[magicnpcs] Field care extinguish threw for helper {}: {}",
                                helper.getUUID(), ex.toString(), ex);
                    }
                    return false;
                }
                succeeded = !recipient.isOnFire();
            }

            if (succeeded) {
                // Cooldowns, demonstration, audio/visual feedback, MCA rescue mood, advancement.
                records.getOrCreateEconomy(helper.getUUID())
                        .startActionCooldown(care.action.actionId(), now, def.cooldown());
                records.getOrCreateEconomy(recipient.getUUID())
                        .startRecipientCareCooldown(now, RECIPIENT_CARE_COOLDOWN_TICKS);
                ar.markDemonstrated();
                records.markModified();

                sl.playSound(null, recipient.blockPosition(),
                        care.action == LessonAction.PUT_OUT_FLAMES
                                ? SoundEvents.FIRE_EXTINGUISH : SoundEvents.WOOL_PLACE,
                        SoundSource.NEUTRAL, 0.5F, 1.0F);
                sl.sendParticles(ParticleTypes.HAPPY_VILLAGER,
                        recipient.getX(), recipient.getY() + recipient.getBbHeight() * 0.6D, recipient.getZ(),
                        3, 0.25D, 0.25D, 0.25D, 0.02D);

                // MCA neighbor rescue mood (§8 R12).
                maybeAwardNeighborRescueMood(sl, records, helper, recipient, ar,
                        care.action == LessonAction.PUT_OUT_FLAMES || beforeHp < recipient.getMaxHealth() * 0.5F, now);

                // Witnessed advancement for trainer (§10 R15).
                FieldAdvancements.awardWitnessedToTrainer(sl, helper, FieldAdvancements.RESCUE);
            }
            return false;
        } finally {
            ctx.leases().release(care.lease);
        }
    }

    /**
     * Shared MCA neighbor rescue mood reward (§8 R12):
     * +1 mood once per rolling 24,000 ticks for actual health increase from below half or real fire
     * extinguished on a different MCA co-resident with no player-caused injury in the last 200 ticks.
     */
    public static void maybeAwardNeighborRescueMood(ServerLevel sl, FieldRecords records,
                                                    Mob helper, LivingEntity recipient,
                                                    FieldRecords.ActorRecord ar,
                                                    boolean qualifyingSeverity, long now) {
        if (!qualifyingSeverity || recipient == null || recipient == helper
                || !MagicNpcsConfig.mcaSocialFeedback() || MagicNpcsConfig.mcaRescueMood() <= 0
                || records == null || records.isReadOnly() || ar == null) {
            return;
        }
        if (ActorPolicy.classify(helper) != ActorPolicy.SubjectClass.MCA_RESIDENT) {
            return;
        }
        if (now - ar.lastRescueMoodTick() < RESCUE_MOOD_WINDOW_TICKS) {
            return;
        }
        // Disqualify if recipient suffered a player-caused injury within 200 ticks (§8 R12).
        if (recipient instanceof Mob rm) {
            ManagedCasterState st = ManagedCasterState.peek(rm);
            if (st != null && st.wasRecentlyHurtByPlayer(now, PLAYER_INJURY_DISQUALIFY_TICKS)) {
                return;
            }
        }
        if (recipient.getLastHurtByMob() instanceof net.minecraft.world.entity.player.Player
                && (recipient.tickCount - recipient.getLastHurtByMobTimestamp()) <= PLAYER_INJURY_DISQUALIFY_TICKS) {
            return;
        }

        HostPolicyHooks.McaHook mca = HostPolicyHooks.mca().orElse(null);
        if (mca == null || !mca.isOperational() || !mca.areSameVillageResidents(helper, recipient)) {
            return;
        }

        // Mark receipt BEFORE calling host so an uncertain exception can never be retried (§8 R12).
        ar.setLastRescueMoodTick(now);
        records.markModified();
        mca.modifyMood(helper, MagicNpcsConfig.mcaRescueMood());
    }
}
