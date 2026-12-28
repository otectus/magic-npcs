package com.otectus.magicnpcs.integration.irons;

import com.otectus.magicnpcs.MagicNpcs;
import com.otectus.magicnpcs.config.MagicNpcsConfig;
import com.otectus.magicnpcs.core.LoadoutData;
import com.otectus.magicnpcs.core.SchoolData;
import com.otectus.magicnpcs.core.adapter.NpcAdapters;
import com.otectus.magicnpcs.core.assignment.ActorPolicy;
import com.otectus.magicnpcs.core.assignment.AssignmentPlan;
import com.otectus.magicnpcs.core.assignment.OwnedChanges;
import com.otectus.magicnpcs.core.assignment.PlanResult;
import com.otectus.magicnpcs.core.caster.CasterGoalListeners;
import com.otectus.magicnpcs.core.caster.CasterMovementGoal;
import com.otectus.magicnpcs.core.caster.ManagedCasterState;
import com.otectus.magicnpcs.core.caster.ReconcileReason;
import com.otectus.magicnpcs.core.caster.ReconcileResult;
import com.otectus.magicnpcs.core.diag.CastTelemetry;
import com.otectus.magicnpcs.core.loadout.LoadoutEquipment;
import com.otectus.magicnpcs.core.loadout.LoadoutManager;
import com.otectus.magicnpcs.core.loadout.NativeAttackPolicy;
import com.otectus.magicnpcs.core.loadout.SpellcasterLoadout;
import com.otectus.magicnpcs.core.persistence.FieldRecords;
import com.otectus.magicnpcs.core.runtime.ServerContext;
import com.otectus.magicnpcs.core.util.AttackGoals;
import io.redspace.ironsspellbooks.api.registry.AttributeRegistry;
import io.redspace.ironsspellbooks.api.registry.SchoolRegistry;
import io.redspace.ironsspellbooks.api.spells.SchoolType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.WrappedGoal;
import net.minecraft.world.entity.ai.goal.target.HurtByTargetGoal;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Transactional, idempotent reconciler for one mob's managed casting state (R02, R03, A03–A05, A10).
 *
 * <p>Guarantees:
 * <ul>
 *   <li>Uses {@link ResolvedPlanFactory} so preview, Inspect, {@code /magicnpcs why}, Tome, and
 *       reconciliation all see the exact same immutable {@link AssignmentPlan};</li>
 *   <li>Semantic equality fast-path preserves goal objects, live cast sessions, mana, cooldowns,
 *       glow, and gear across unchanged reloads regardless of catalog generation;</li>
 *   <li>Preflights mana attributes and castable entries BEFORE mutating goals, attributes, economy,
 *       or equipment, and unwinds only owned changes on error;</li>
 *   <li>Tracks exact owned goal/retaliation instances and prior attribute bases so foreign goals and
 *       foreign attribute modifiers are never clobbered;</li>
 *   <li>Retains live cooldown deadlines across school/loadout swaps and unloads via {@link FieldRecords}.</li>
 * </ul>
 */
public final class CasterReconciler {

    private static final Set<UUID> CLAMP_REPORTED = Collections.synchronizedSet(new HashSet<>());

    private CasterReconciler() {}

    /** Clear per-server clamp warning suppression on server stop (R03). */
    public static void clearClampWarnings() {
        CLAMP_REPORTED.clear();
    }

    /** Read-only immutable plan preview (zero NBT writes, zero RNG, zero mutations). */
    public static PlanResult preview(Mob mob) {
        return ResolvedPlanFactory.preview(mob);
    }

    /**
     * Bring {@code mob}'s managed casting state in line with the current catalog, config, role,
     * lesson, and manual choices.
     */
    public static ReconcileResult reconcile(Mob mob, ReconcileReason reason) {
        if (mob == null || mob.level().isClientSide()) {
            return ReconcileResult.of(ReconcileResult.Outcome.NOT_APPLICABLE,
                    ReconcileResult.ReasonCode.CLIENT_SIDE);
        }
        ServerContext ctx = ServerContext.current();
        if (ctx != null && ctx.isDuplicateUuidQuarantined(mob.getUUID())) {
            return ReconcileResult.of(ReconcileResult.Outcome.NOT_APPLICABLE,
                    ReconcileResult.ReasonCode.SUPPRESSED, "duplicate live UUID quarantined");
        }
        ManagedCasterState state = ManagedCasterState.peek(mob);
        if (state != null && state.heldForTest()) {
            return ReconcileResult.of(ReconcileResult.Outcome.UNCHANGED,
                    ReconcileResult.ReasonCode.HELD_FOR_TEST);
        }

        // Guard per-actor server-thread transactions against reentrant reconciliation.
        if (state != null && !state.owned().tryBeginTransaction()) {
            return ReconcileResult.of(ReconcileResult.Outcome.UNCHANGED, ReconcileResult.ReasonCode.UNCHANGED);
        }
        try {
            PlanResult planned = ResolvedPlanFactory.planForCommit(mob);
            AssignmentPlan plan = planned.plan();
            NpcSpellAttackGoal installed = findSpellGoal(mob);
            boolean hasAnyGoal = findWrappedSpellGoal(mob) != null
                    || findOwnedMovementGoalCount(mob) > 0;

            ReconcileResult result;
            if (!planned.hasActiveCasting()) {
                result = hasAnyGoal || (state != null && state.owned().installedPlan() != null)
                        ? remove(mob, planned.reason(), planned.detail())
                        : ReconcileResult.of(ReconcileResult.Outcome.NOT_APPLICABLE,
                                planned.reason(), planned.detail());
            } else if (installed != null && state != null
                    && state.matchesPlan(plan)
                    && ownedGoalsIntactForPlan(mob, state, plan)) {
                // Semantic equality fast path (R02 / A03): refresh catalog generation in place, repair
                // lost suppression wrappers if needed, and leave live cast/mana/cooldowns/goals intact!
                reapplySuppressionIfLost(mob, state);
                state.adopt(plan.sourceId(), plan.canonicalFingerprint(), LoadoutManager.generation());
                result = ReconcileResult.of(ReconcileResult.Outcome.UNCHANGED,
                        ReconcileResult.ReasonCode.UNCHANGED);
            } else {
                result = install(mob, plan, hasAnyGoal);
            }

            if (state != null || result.outcome() != ReconcileResult.Outcome.NOT_APPLICABLE) {
                ManagedCasterState.of(mob).recordResult(result);
            } else if (NpcAdapters.resolve(mob).schoolAssignable(mob)) {
                // Track initial rank/level on progression NPCs (Recruits / Easy NPC) even below minRankToCast
                // so checkPeriodicRefresh detects promotions into caster eligibility (A11 / R13).
                ManagedCasterState st = ManagedCasterState.of(mob);
                st.setLastKnownAdapterLevel(NpcAdapters.resolve(mob).level(mob));
                st.recordResult(result);
            }
            if (result.outcome() != ReconcileResult.Outcome.NOT_APPLICABLE) {
                if (CastTelemetry.isTraceEnabled()) {
                    CastTelemetry.recordReconcile(ManagedCasterState.gameTime(mob), mob.getUUID(),
                            String.valueOf(EntityType.getKey(mob.getType())),
                            result.outcome().name(), result.reason().name(),
                            LoadoutManager.generation(),
                            ctx == null ? 0 : ctx.leases().activeLeaseCount());
                } else {
                    CastTelemetry.recordReconcile(0L, null, null, result.outcome().name(), null, 0, 0);
                }
            }
            if (MagicNpcsConfig.debugLogging() && result.outcome() != ReconcileResult.Outcome.NOT_APPLICABLE) {
                MagicNpcs.LOGGER.info("[reconcile:{}] {} — {}", reason.name().toLowerCase(Locale.ROOT),
                        EntityType.getKey(mob.getType()), result.describe());
            }
            return result;
        } finally {
            if (state != null) {
                state.owned().endTransaction();
            }
        }
    }

    // --- transactional install (A04, A05, R02, R03) ----------------------------------------------

    private static ReconcileResult install(Mob mob, AssignmentPlan plan, boolean replacing) {
        SpellcasterLoadout loadout = plan.loadout();

        // 1. PREFLIGHT FIRST (A05): verify attributes and construct prospective goal BEFORE touching
        //    any existing goal, attribute base, economy, suppression, or equipment!
        AttributeInstance maxMana = mob.getAttribute(AttributeRegistry.MAX_MANA.get());
        AttributeInstance manaRegen = mob.getAttribute(AttributeRegistry.MANA_REGEN.get());
        if (maxMana == null || manaRegen == null) {
            return ReconcileResult.of(ReconcileResult.Outcome.FAILED,
                    ReconcileResult.ReasonCode.NO_MANA_ATTRIBUTES,
                    EntityType.getKey(mob.getType()) + " has no Iron's mana attributes");
        }
        NpcSpellAttackGoal prospectiveGoal = new NpcSpellAttackGoal(mob, loadout);
        if (prospectiveGoal.castableEntries().isEmpty()) {
            return ReconcileResult.of(ReconcileResult.Outcome.FAILED,
                    ReconcileResult.ReasonCode.NO_CASTABLE_SPELLS,
                    "loadout " + loadout.source() + " has " + loadout.spells().size()
                            + " spell(s), none castable — run /magicnpcs validate");
        }
        CasterMovementGoal prospectiveMove = plan.allowMovementGoal()
                ? new CasterMovementGoal(mob, prospectiveGoal.castableEntries(), MagicNpcsConfig.casterMovementSpeed())
                : null;

        ManagedCasterState state = ManagedCasterState.of(mob);
        OwnedChanges owned = state.owned();
        owned.setEntityIdentityHash(System.identityHashCode(mob));

        // 2. Hydrate live cooldowns/mana from durable FieldRecords before touching economy (A10 / R08).
        state.hydrateFromEconomy(mob);

        // 3. Cancel any incompatible live cast session once, remove previous owned goals only.
        NpcSpellAttackGoal priorGoal = findSpellGoal(mob);
        if (priorGoal != null && priorGoal.session() != null && priorGoal.session().isRunning()) {
            priorGoal.session().cancel(MobCastSession.CancelReason.RECONCILED);
        }
        if (replacing || owned.ownedCastGoal() != null || owned.ownedMovementGoal() != null) {
            removeSpellGoals(mob, owned);
        }

        try {
            // 4. Attribute bases with ownership & foreign-conflict tracking (R03 / A05).
            double desiredMax = plan.desiredMaxMana();
            if (owned.tryClaimMaxManaWrite(maxMana.getBaseValue(), desiredMax)) {
                maxMana.setBaseValue(desiredMax);
                owned.recordActualMaxManaBase(maxMana.getBaseValue());
                reportClamp(mob, "max_mana", desiredMax, maxMana.getBaseValue());
            }
            double desiredRegen = plan.desiredManaRegen();
            if (owned.tryClaimManaRegenWrite(manaRegen.getBaseValue(), desiredRegen)) {
                manaRegen.setBaseValue(desiredRegen);
                owned.recordActualManaRegenBase(manaRegen.getBaseValue());
                reportClamp(mob, "mana_regen", desiredRegen, manaRegen.getBaseValue());
            }

            // 5. Durable mana initialization/rehydration & clamp (A10 / R08).
            if (state.claimManaInitialisation()) {
                IronsBridge.initOrRehydrateMana(mob, maxMana.getValue());
            } else {
                IronsBridge.clampMana(mob, maxMana.getValue());
                IronsBridge.snapshotEconomy(mob);
            }

            // 6. Normalize cooldown keys canonically WITHOUT dropping live deadlines for absent spells (A10)!
            state.normalizeCooldownKeys(IronsBridge::canonicalId);

            // 7. Equipment (delayed until preflight passed; never fails whole install on host refusal).
            applyEquipmentSafely(mob, loadout);

            // 8. Native attack suppression policy (MCA always yields, never suppresses).
            applyNativeAttackPolicy(mob, plan, state);

            // 9. Install exact tracked goals.
            int priority = plan.goalPriority();
            mob.goalSelector.addGoal(priority, prospectiveGoal);
            owned.setOwnedCastGoal(prospectiveGoal, priority);
            state.heartbeat(mob.tickCount);

            if (prospectiveMove != null) {
                mob.goalSelector.addGoal(priority + 1, prospectiveMove);
                owned.setOwnedMovementGoal(prospectiveMove, true);
            } else {
                owned.setOwnedMovementGoal(null, false);
            }

            // 10. Villager self-defense (tracked exact HurtByTargetGoal; never installed on MCA!).
            reconcileSelfDefense(mob, plan, state);

            // 11. Persist base sampled picks into FieldRecords if generated from a school (R02).
            if (!plan.baseSampledPicks().isEmpty() && plan.schoolId() != null
                    && mob.level() instanceof ServerLevel sl) {
                FieldRecords records = FieldRecords.get(sl);
                if (records != null && !records.isReadOnly()) {
                    FieldRecords.ActorRecord ar = records.getOrCreateActor(
                            mob.getUUID(), domainOf(mob), sl.getSeed(), ManagedCasterState.gameTime(mob));
                    ar.setSampledPicks(plan.schoolId(), plan.baseSampledPicks());
                    records.markModified();
                }
            }

            owned.setInstalledPlan(plan);
            state.adopt(plan.sourceId(), plan.canonicalFingerprint(), LoadoutManager.generation());
            state.setLastKnownAdapterLevel(NpcAdapters.resolve(mob).level(mob));
            IronsSpellcasterHandler.recordResidentSnapshot(mob, state);

            if (MagicNpcsConfig.debugLogging()) {
                MagicNpcs.LOGGER.info("[magicnpcs] {} casting goal at priority {} (source {}, kind {}, {})",
                        replacing ? "replaced" : "installed", priority, plan.sourceId(),
                        plan.sourceKind(), loadout.nativeAttack().jsonValue());
            }
            CasterGoalListeners.fireGoalChanged(mob);
            return ReconcileResult.of(replacing ? ReconcileResult.Outcome.UPDATED
                    : ReconcileResult.Outcome.INSTALLED, ReconcileResult.ReasonCode.OK);
        } catch (RuntimeException ex) {
            // Unwind only owned deltas on unexpected failure (R02).
            MagicNpcs.LOGGER.error("[magicnpcs] failed installing casting plan for {}; unwinding owned changes",
                    EntityType.getKey(mob.getType()), ex);
            unwindOwned(mob, state);
            return ReconcileResult.of(ReconcileResult.Outcome.FAILED,
                    ReconcileResult.ReasonCode.NO_CASTABLE_SPELLS, "install threw: " + ex.getMessage());
        }
    }

    private static void unwindOwned(Mob mob, ManagedCasterState state) {
        OwnedChanges owned = state.owned();
        try {
            removeSpellGoals(mob, owned);
            releaseNativeAttackPolicy(mob, state);
            removeOwnedSelfDefense(mob, state);
            restoreAttributesIfUnchanged(mob, owned);
        } catch (RuntimeException ignored) {
            // Keep unwind best-effort and never mask original failure.
        }
        owned.clearGoalReferences();
        owned.setInstalledPlan(null);
        state.adopt(null, null, LoadoutManager.generation());
    }

    /** Remove every Magic NPCs-owned behaviour and conditionally restore prior attribute bases (R03 / A05). */
    private static ReconcileResult remove(Mob mob, ReconcileResult.ReasonCode reason, String detail) {
        ManagedCasterState state = ManagedCasterState.peek(mob);
        OwnedChanges owned = state == null ? null : state.owned();
        if (state != null) {
            IronsBridge.snapshotEconomy(mob);
        }
        removeSpellGoals(mob, owned);
        if (state != null) {
            releaseNativeAttackPolicy(mob, state);
            removeOwnedSelfDefense(mob, state);
            restoreAttributesIfUnchanged(mob, owned);
            owned.clearGoalReferences();
            owned.setInstalledPlan(null);
            state.adopt(null, null, LoadoutManager.generation());
        }
        com.otectus.magicnpcs.core.feedback.Telegraphs.clearStrandedGlow(mob);
        CasterGoalListeners.fireGoalChanged(mob);
        return ReconcileResult.of(ReconcileResult.Outcome.REMOVED, reason, detail);
    }

    private static void restoreAttributesIfUnchanged(Mob mob, OwnedChanges owned) {
        if (owned == null) {
            return;
        }
        AttributeInstance maxMana = mob.getAttribute(AttributeRegistry.MAX_MANA.get());
        if (maxMana != null) {
            Double restoreMax = owned.consumeMaxManaRestoreIfUnchanged(maxMana.getBaseValue());
            if (restoreMax != null) {
                maxMana.setBaseValue(restoreMax);
            }
        }
        AttributeInstance manaRegen = mob.getAttribute(AttributeRegistry.MANA_REGEN.get());
        if (manaRegen != null) {
            Double restoreRegen = owned.consumeManaRegenRestoreIfUnchanged(manaRegen.getBaseValue());
            if (restoreRegen != null) {
                manaRegen.setBaseValue(restoreRegen);
            }
        }
    }

    private static void applyNativeAttackPolicy(Mob mob, AssignmentPlan plan, ManagedCasterState state) {
        if (plan.suppressNativeAttack()) {
            if (state.nativeAttackSuppressed() && AttackGoals.hasSuppressedGoals(mob)) {
                return;
            }
            List<String> suppressed = AttackGoals.suppressNativeAttackGoals(mob);
            state.setNativeAttackSuppressed(true);
            if (!suppressed.isEmpty()) {
                MagicNpcs.LOGGER.info("[magicnpcs] {} ({}): native_attack=suppress is holding {} inert",
                        EntityType.getKey(mob.getType()), plan.sourceId(), String.join(", ", suppressed));
            }
            return;
        }
        releaseNativeAttackPolicy(mob, state);
    }

    private static void reapplySuppressionIfLost(Mob mob, ManagedCasterState state) {
        if (state == null || !state.nativeAttackSuppressed() || AttackGoals.hasSuppressedGoals(mob)) {
            return;
        }
        List<String> suppressed = AttackGoals.suppressNativeAttackGoals(mob);
        if (!suppressed.isEmpty()) {
            MagicNpcs.LOGGER.info("[magicnpcs] {}: native attack suppression was lost and has been "
                            + "re-applied to {}", EntityType.getKey(mob.getType()),
                    String.join(", ", suppressed));
        }
    }

    private static void releaseNativeAttackPolicy(Mob mob, ManagedCasterState state) {
        if (!state.nativeAttackSuppressed() && !AttackGoals.hasSuppressedGoals(mob)) {
            return;
        }
        List<String> restored = AttackGoals.releaseNativeAttackGoals(mob);
        state.setNativeAttackSuppressed(false);
        if (!restored.isEmpty() && MagicNpcsConfig.debugLogging()) {
            MagicNpcs.LOGGER.info("[magicnpcs] {}: released native attack goals {}",
                    EntityType.getKey(mob.getType()), String.join(", ", restored));
        }
    }

    /**
     * Exact owned topology check (A04 / R03): verifies exact tracked goal identities, expected counts
     * (1 cast goal, 1 movement goal when expected or 0 for MCA, 1 tracked retaliation goal if owned),
     * zero duplicates, and intact suppression wrappers.
     */
    public static boolean ownedGoalsIntact(Mob mob) {
        ManagedCasterState state = ManagedCasterState.peek(mob);
        if (state == null || state.owned().installedPlan() == null) {
            int strayCast = 0;
            int strayMove = 0;
            for (WrappedGoal w : mob.goalSelector.getAvailableGoals()) {
                if (isOurSpellGoal(w.getGoal())) strayCast++;
                else if (w.getGoal() instanceof CasterMovementGoal) strayMove++;
            }
            return strayCast == 0 && strayMove == 0 && (state == null || state.loadoutHash() == null);
        }
        return ownedGoalsIntactForPlan(mob, state, state.owned().installedPlan());
    }

    private static boolean ownedGoalsIntactForPlan(Mob mob, ManagedCasterState state, AssignmentPlan plan) {
        OwnedChanges owned = state.owned();
        int spellGoals = 0;
        int movementGoals = 0;
        boolean exactCastPresent = false;
        boolean exactMovePresent = !plan.allowMovementGoal();

        for (WrappedGoal wrapped : mob.goalSelector.getAvailableGoals()) {
            Goal goal = wrapped.getGoal();
            if (isOurSpellGoal(goal)) {
                spellGoals++;
                if (goal == owned.ownedCastGoal() && wrapped.getPriority() == plan.goalPriority()) {
                    exactCastPresent = true;
                }
            } else if (goal instanceof CasterMovementGoal) {
                movementGoals++;
                if (plan.allowMovementGoal() && goal == owned.ownedMovementGoal()) {
                    exactMovePresent = true;
                }
            }
        }
        int expectedMove = plan.allowMovementGoal() ? 1 : 0;
        if (spellGoals != 1 || movementGoals != expectedMove || !exactCastPresent || !exactMovePresent) {
            return false;
        }
        if (plan.allowSelfDefenseGoal()) {
            boolean foundSelfDefense = false;
            Goal expectedSd = owned.ownedSelfDefenseGoal();
            for (WrappedGoal w : mob.targetSelector.getAvailableGoals()) {
                if (expectedSd != null ? w.getGoal() == expectedSd : w.getGoal() instanceof HurtByTargetGoal) {
                    foundSelfDefense = true;
                    break;
                }
            }
            if (!foundSelfDefense) {
                return false;
            }
        } else if (owned.ownedSelfDefenseGoal() != null) {
            return false;
        }
        return state.nativeAttackSuppressed() == AttackGoals.hasSuppressedGoals(mob);
    }

    /** Remove only Magic NPCs-owned casting & movement goals via {@code GoalSelector#removeGoal}. */
    static void removeSpellGoals(Mob mob) {
        ManagedCasterState state = ManagedCasterState.peek(mob);
        removeSpellGoals(mob, state == null ? null : state.owned());
    }

    private static void removeSpellGoals(Mob mob, OwnedChanges owned) {
        List<Goal> ours = new ArrayList<>(3);
        for (WrappedGoal wrapped : mob.goalSelector.getAvailableGoals()) {
            Goal goal = wrapped.getGoal();
            if (isOurSpellGoal(goal) || goal instanceof CasterMovementGoal
                    || (owned != null && (goal == owned.ownedCastGoal() || goal == owned.ownedMovementGoal()))) {
                ours.add(goal);
            }
        }
        for (Goal goal : ours) {
            mob.goalSelector.removeGoal(goal);
        }
        if (owned != null) {
            owned.setOwnedCastGoal(null, owned.expectedPriority());
            owned.setOwnedMovementGoal(null, false);
        }
    }

    private static int findOwnedMovementGoalCount(Mob mob) {
        int count = 0;
        for (WrappedGoal w : mob.goalSelector.getAvailableGoals()) {
            if (w.getGoal() instanceof CasterMovementGoal) {
                count++;
            }
        }
        return count;
    }

    // --- villager self-defense with exact owned identity (A04 / R03) -----------------------------

    private static void reconcileSelfDefense(Mob mob, AssignmentPlan plan, ManagedCasterState state) {
        if (!plan.allowSelfDefenseGoal() || !(mob instanceof PathfinderMob pm)) {
            removeOwnedSelfDefense(mob, state);
            return;
        }
        OwnedChanges owned = state.owned();
        if (owned.ownedSelfDefenseGoal() != null) {
            for (WrappedGoal w : mob.targetSelector.getAvailableGoals()) {
                if (w.getGoal() == owned.ownedSelfDefenseGoal()) {
                    state.setSelfDefenseGranted(true);
                    return; // our exact retaliation goal is already installed
                }
            }
        }
        // If another mod already installed a HurtByTargetGoal, do NOT claim ownership of it (A04)!
        for (WrappedGoal w : mob.targetSelector.getAvailableGoals()) {
            if (w.getGoal() instanceof HurtByTargetGoal) {
                owned.setOwnedSelfDefenseGoal(null, false);
                state.setSelfDefenseGranted(false);
                return;
            }
        }
        OwnedSelfDefenseGoal sd = new OwnedSelfDefenseGoal(pm);
        mob.targetSelector.addGoal(1, sd);
        owned.setOwnedSelfDefenseGoal(sd, true);
        state.setSelfDefenseGranted(true);
    }

    /** Marker subclass so even across reloads we only ever remove Magic NPCs' own retaliation goal (A04). */
    static final class OwnedSelfDefenseGoal extends HurtByTargetGoal {
        OwnedSelfDefenseGoal(PathfinderMob mob) {
            super(mob);
        }
    }

    static void removeSelfDefense(Mob mob) {
        removeOwnedSelfDefense(mob, ManagedCasterState.peek(mob));
    }

    private static void removeOwnedSelfDefense(Mob mob, ManagedCasterState state) {
        Goal tracked = state == null ? null : state.owned().ownedSelfDefenseGoal();
        List<Goal> toRemove = new ArrayList<>(1);
        for (WrappedGoal wrapped : mob.targetSelector.getAvailableGoals()) {
            Goal g = wrapped.getGoal();
            if (g == tracked || g instanceof OwnedSelfDefenseGoal) {
                toRemove.add(g);
            }
        }
        toRemove.forEach(mob.targetSelector::removeGoal);
        if (state != null) {
            state.owned().setOwnedSelfDefenseGoal(null, false);
            state.setSelfDefenseGranted(false);
        }
    }

    // --- equipment (R02: only after preflight, never throws on host refusal) ---------------------

    private static void applyEquipmentSafely(Mob mob, SpellcasterLoadout loadout) {
        // §8 R10: Leave civilian equipment and MCA inventories strictly untouched.
        if (ActorPolicy.classify(mob) == ActorPolicy.SubjectClass.MCA_RESIDENT) {
            return;
        }
        boolean globalGear = loadout.equipment() == null && MagicNpcsConfig.SPAWN_WITH_GEAR_CHANCE.get() > 0.0;
        if (loadout.equipment() == null && !globalGear) {
            return;
        }
        String mark = equipmentMark(loadout);
        String applied = LoadoutData.getEquippedFor(mob);
        if (mark.equals(applied)
                || (LoadoutData.LEGACY_EQUIPMENT_MARK.equals(applied) && loadout.equipment() == null)) {
            return;
        }
        try {
            if (loadout.equipment() != null) {
                applyWeightedEquipment(mob, loadout.equipment());
            } else {
                maybeGiveSpellFocus(mob);
            }
            LoadoutData.setEquippedFor(mob, mark);
        } catch (RuntimeException ex) {
            MagicNpcs.LOGGER.warn("[magicnpcs] skipping optional equipment placement for {}: {}",
                    EntityType.getKey(mob.getType()), ex.toString());
        }
    }

    private static String equipmentMark(SpellcasterLoadout loadout) {
        return loadout.source() + "#" + (loadout.equipment() == null
                ? "global" : Integer.toHexString(loadout.equipment().hashCode()));
    }

    private static void applyWeightedEquipment(Mob mob, LoadoutEquipment equipment) {
        if (equipment.chance() <= 0.0 || mob.getRandom().nextDouble() >= equipment.chance()) {
            return;
        }
        equipHand(mob, InteractionHand.MAIN_HAND, equipment.mainhand(), equipment.onlyIfEmpty());
        equipHand(mob, InteractionHand.OFF_HAND, equipment.offhand(), equipment.onlyIfEmpty());
    }

    private static void equipHand(Mob mob, InteractionHand hand,
                                  List<LoadoutEquipment.WeightedItem> candidates, boolean onlyIfEmpty) {
        if (candidates == null || candidates.isEmpty()) {
            return;
        }
        if (onlyIfEmpty && !mob.getItemInHand(hand).isEmpty()) {
            return;
        }
        ResourceLocation itemId = LoadoutEquipment.pick(candidates, mob.getRandom());
        if (itemId == null) {
            return;
        }
        Item item = BuiltInRegistries.ITEM.getOptional(itemId).orElse(null);
        if (item == null) {
            MagicNpcs.LOGGER.warn("Loadout equipment references unknown item '{}' — skipping", itemId);
            return;
        }
        if (!NpcAdapters.resolve(mob).setHeldItem(mob, hand, new ItemStack(item))) {
            mob.setItemInHand(hand, new ItemStack(item));
        }
    }

    private static void maybeGiveSpellFocus(Mob mob) {
        double chance = MagicNpcsConfig.SPAWN_WITH_GEAR_CHANCE.get();
        if (chance <= 0.0 || !mob.getItemInHand(InteractionHand.MAIN_HAND).isEmpty()) {
            return;
        }
        if (mob.getRandom().nextDouble() >= chance) {
            return;
        }
        BuiltInRegistries.ITEM.getTag(preferredFocusTag(mob)).ifPresent(holders -> {
            if (holders.size() == 0) return;
            Item item = holders.get(mob.getRandom().nextInt(holders.size())).value();
            if (!NpcAdapters.resolve(mob).setHeldItem(mob, InteractionHand.MAIN_HAND, new ItemStack(item))) {
                mob.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(item));
            }
        });
    }

    private static TagKey<Item> preferredFocusTag(Mob mob) {
        if (MagicNpcsConfig.SCHOOLS_SCHOOL_AWARE_FOCUS.get()) {
            ResourceLocation school = SchoolData.getSchool(mob);
            TagKey<Item> schoolTag = school == null ? null : IronsBridge.schoolFocusTag(school);
            if (schoolTag != null
                    && BuiltInRegistries.ITEM.getTag(schoolTag).map(h -> h.size() > 0).orElse(false)) {
                return schoolTag;
            }
        }
        return IronsBridge.SPELL_FOCUSES;
    }

    // --- helpers & existing public surface -------------------------------------------------------

    private static void reportClamp(Mob mob, String attribute, double wanted, double actual) {
        if (Math.abs(wanted - actual) <= 0.5) {
            return;
        }
        if (CLAMP_REPORTED.size() > 512) {
            CLAMP_REPORTED.clear();
        }
        if (!CLAMP_REPORTED.add(mob.getUUID())) {
            return;
        }
        MagicNpcs.LOGGER.debug("[magicnpcs] {} ({}): {} clamped to {} (wanted {}) — see /magicnpcs why [MANA_CLAMPED]",
                mob.getName().getString(), EntityType.getKey(mob.getType()), attribute, actual, wanted);
    }

    static double desiredMaxMana(Mob mob, double baseMana) {
        return baseMana
                * MagicNpcsConfig.MANA_MULTIPLIER.get()
                * NpcAdapters.resolve(mob).manaScale(mob)
                * difficultyFactor(mob);
    }

    private static double difficultyFactor(Mob mob) {
        if (!MagicNpcsConfig.DIFFICULTY_SCALING.get()) {
            return 1.0;
        }
        return switch (mob.level().getDifficulty()) {
            case EASY -> 0.85;
            case HARD -> 1.2;
            default -> 1.0;
        };
    }

    static SpellcasterLoadout schoolLoadoutFor(Mob mob, ResourceLocation schoolId) {
        if (schoolId == null || !MagicNpcsConfig.SCHOOLS_ENABLED.get()) {
            return null;
        }
        SchoolType school = SchoolRegistry.getSchool(schoolId);
        return school == null ? null : SchoolSpellPool.buildLoadout(school, mob);
    }

    static boolean mayHaveSchoolData(Mob mob) {
        return SchoolData.hasPersistentRoot(mob)
                || mob instanceof Villager
                || mob.getTags().contains(IronsSpellcasterHandler.MANUAL_SCHOOL_TAG)
                || NpcAdapters.resolve(mob).schoolAssignable(mob);
    }

    static String domainOf(Mob mob) {
        return switch (ActorPolicy.classify(mob)) {
            case MCA_RESIDENT -> "mca";
            case VANILLA_VILLAGER -> "vanilla";
            case RECRUIT -> "recruit";
            default -> "other:" + EntityType.getKey(mob.getType());
        };
    }

    public static NpcSpellAttackGoal findSpellGoal(Mob mob) {
        for (WrappedGoal wrapped : mob.goalSelector.getAvailableGoals()) {
            if (wrapped.getGoal() instanceof NpcSpellAttackGoal goal) {
                return goal;
            }
        }
        return null;
    }

    public static void cancelCastForDialog(Mob mob) {
        NpcSpellAttackGoal goal = findSpellGoal(mob);
        MobCastSession session = goal == null ? null : goal.session();
        if (session != null && session.isRunning()) {
            session.cancel(MobCastSession.CancelReason.DIALOG_OPENED);
        }
    }

    public static WrappedGoal findWrappedSpellGoal(Mob mob) {
        for (WrappedGoal wrapped : mob.goalSelector.getAvailableGoals()) {
            if (isOurSpellGoal(wrapped.getGoal())) {
                return wrapped;
            }
        }
        return null;
    }

    public static boolean isOurSpellGoal(Goal goal) {
        return goal instanceof NpcSpellAttackGoal;
    }

    @SuppressWarnings("unused")
    private static final Difficulty[] DIFFICULTIES = Difficulty.values();
}
