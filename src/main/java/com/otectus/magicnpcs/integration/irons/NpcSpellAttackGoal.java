package com.otectus.magicnpcs.integration.irons;

import com.otectus.magicnpcs.MagicNpcs;
import com.otectus.magicnpcs.api.event.MagicNpcCastEvent;
import com.otectus.magicnpcs.config.MagicNpcsConfig;
import com.otectus.magicnpcs.core.SchoolData;
import com.otectus.magicnpcs.core.adapter.NpcAdapter;
import com.otectus.magicnpcs.core.adapter.NpcAdapters;
import com.otectus.magicnpcs.core.assignment.ActorPolicy;
import com.otectus.magicnpcs.core.assignment.HostPolicyHooks;
import com.otectus.magicnpcs.core.caster.ActionLease;
import com.otectus.magicnpcs.core.caster.CastIntent;
import com.otectus.magicnpcs.core.caster.ManagedCasterState;
import com.otectus.magicnpcs.core.caster.RecipientPolicy;
import com.otectus.magicnpcs.core.caster.SpellEligibility;
import com.otectus.magicnpcs.core.feedback.Telegraphs;
import com.otectus.magicnpcs.core.loadout.CastCondition;
import com.otectus.magicnpcs.core.loadout.CooldownResolver;
import com.otectus.magicnpcs.core.loadout.LoadoutEntry;
import com.otectus.magicnpcs.core.loadout.LoadoutManager;
import com.otectus.magicnpcs.core.loadout.LoadoutPhase;
import com.otectus.magicnpcs.core.loadout.NativeAttackPolicy;
import com.otectus.magicnpcs.core.loadout.SpellcasterLoadout;
import com.otectus.magicnpcs.core.persistence.FieldRecords;
import com.otectus.magicnpcs.core.runtime.ServerContext;
import com.otectus.magicnpcs.core.training.LessonAction;
import com.otectus.magicnpcs.core.training.LessonDefinition;
import com.otectus.magicnpcs.core.training.RecipientEligibility;
import com.otectus.magicnpcs.core.training.TrainingCatalog;
import com.otectus.magicnpcs.core.util.AttackGoals;
import com.otectus.magicnpcs.core.util.LineOfFire;
import io.redspace.ironsspellbooks.api.spells.AbstractSpell;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.Goal;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Universal NPC casting goal driving spell selection from a datapack or resident
 * {@link SpellcasterLoadout}, unified through {@link CastCoordinator}, {@link RecipientPolicy},
 * {@link RecipientEligibility}, and active field lessons (R04, R05, R07, A06, A07, A08, A12).
 *
 * <p>Selection priority (§7 R05):
 * <ol>
 *   <li>Safety and host veto;</li>
 *   <li>Self rescue at &le;25% HP;</li>
 *   <li>Eligible aid to an ally at &le;25% HP;</li>
 *   <li>Active equipped magical lesson trigger (reserving its spell against ordinary AI);</li>
 *   <li>Ordinary eligible entries with existing weights, reactive bonuses, and resident triggers.</li>
 * </ol>
 */
public class NpcSpellAttackGoal extends Goal {
    private static final int ADAPTER_REFRESH_TICKS = 100;
    private static final double EMERGENCY_HP_THRESHOLD = 0.25D;
    private static final long SAFETY_BLOCK_BACKOFF_TICKS = 20L;
    private static final ResourceLocation OAKSKIN_EFFECT_ID = ResourceLocation.fromNamespaceAndPath("irons_spellbooks", "oakskin");
    private static final ResourceLocation HEAL_SPELL_ID = ResourceLocation.fromNamespaceAndPath("irons_spellbooks", "heal");
    private static final ResourceLocation GREATER_HEAL_SPELL_ID = ResourceLocation.fromNamespaceAndPath("irons_spellbooks", "greater_heal");
    private static final ResourceLocation OAKSKIN_SPELL_ID = ResourceLocation.fromNamespaceAndPath("irons_spellbooks", "oakskin");

    private final Mob mob;
    private final SpellcasterLoadout loadout;
    private final List<Resolved> spells = new ArrayList<>();
    private final boolean hasSupportSpell;
    private final int builtForGeneration;

    private NpcAdapter adapter;
    private int adapterResolvedAt = Integer.MIN_VALUE;
    private int windupRemaining;
    private int clearShotSecondCheckAt = -1;
    private boolean clearShotSecondCheckPassed;
    private boolean glowApplied;
    private Selection chosen;
    private ActionLease.Token windupLease;
    private MobCastSession session;

    public NpcSpellAttackGoal(Mob mob, SpellcasterLoadout loadout) {
        this.mob = mob;
        this.loadout = loadout;
        this.builtForGeneration = LoadoutManager.generation();
        boolean support = false;
        Map<ResourceLocation, Resolved> byCanonicalId = new HashMap<>();
        for (LoadoutEntry entry : loadout.spells()) {
            AbstractSpell spell = IronsBridge.getSpell(entry.spell());
            if (spell == null) {
                IronsBridge.warnUnknownSpell(loadout.source(), loadout.entityType(), entry.spell());
                continue;
            }
            if (!IronsBridge.isAllowedSpell(spell)) {
                continue;
            }
            if (!SpellCompat.castableByMob(spell)) {
                MagicNpcs.LOGGER.warn("Loadout {} ({}): spell {} is not cast by mobs — {}; skipping it.",
                        loadout.source(), loadout.entityType(), entry.spell(),
                        SpellCompat.unsupportedReason(spell));
                continue;
            }
            ResourceLocation canonical = spell.getSpellResource();
            ResourceLocation canonId = canonical == null ? entry.spell() : canonical;
            Resolved existing = byCanonicalId.get(canonId);
            if (existing != null) {
                warnDuplicateAlias(loadout, existing, entry, canonId);
                continue;
            }
            CastIntent resolvedIntent = resolveIntent(entry, canonId);
            if (resolvedIntent == null) {
                MagicNpcs.LOGGER.warn("Loadout {} ({}): support spell {} has no safe recipient binding — skipping it.",
                        loadout.source(), loadout.entityType(), canonId);
                continue;
            }
            support |= entry.role() == LoadoutEntry.Role.SUPPORT;
            Resolved resolved = new Resolved(entry, spell, canonId, resolvedIntent);
            spells.add(resolved);
            byCanonicalId.put(canonId, resolved);
        }
        this.hasSupportSpell = support;
        setFlags(MagicNpcsConfig.castingGoalUsesLookFlag() ? EnumSet.of(Flag.LOOK) : EnumSet.noneOf(Flag.class));
    }

    private static CastIntent resolveIntent(LoadoutEntry entry, ResourceLocation canonicalId) {
        if (entry.role() == LoadoutEntry.Role.ATTACK) {
            return CastIntent.ATTACK;
        }
        RecipientPolicy.Rule rule = RecipientPolicy.ruleFor(canonicalId);
        if (entry.recipient() != null) {
            return switch (entry.recipient()) {
                case ATTACK -> null;
                case SELF -> rule.classification() == RecipientPolicy.Classification.ALLY_ENTITY
                        || rule.classification() == RecipientPolicy.Classification.ALLY_AREA_FIELD
                        ? null : CastIntent.SELF;
                case ALLY -> rule.classification() == RecipientPolicy.Classification.ALLY_ENTITY
                        || rule.classification() == RecipientPolicy.Classification.ALLY_AREA_FIELD
                        || rule.classification() == RecipientPolicy.Classification.SELF_OR_EXPLICIT_ALLY
                        ? CastIntent.ALLY : null;
                case SELF_AREA -> CastIntent.SELF_AREA;
            };
        }
        return rule.defaultSupportIntent();
    }

    private static void warnDuplicateAlias(SpellcasterLoadout loadout, Resolved kept,
                                           LoadoutEntry dropped, ResourceLocation canonical) {
        MagicNpcs.LOGGER.warn("Loadout {} ({}): '{}' and '{}' are both {} — keeping the first and "
                        + "dropping the second, so the spell has one cooldown and one weight.",
                loadout.source(), loadout.entityType(), kept.entry().spell(), dropped.spell(), canonical);
        if (!java.util.Objects.equals(kept.entry().cooldownTicks(), dropped.cooldownTicks())
                || !java.util.Objects.equals(kept.entry().cooldownMultiplier(), dropped.cooldownMultiplier())
                || kept.entry().level() != dropped.level()) {
            MagicNpcs.LOGGER.warn("Loadout {} ({}): the dropped entry '{}' overrides cooldown/level "
                            + "differently from '{}'. The first entry's values apply.",
                    loadout.source(), loadout.entityType(), dropped.spell(), kept.entry().spell());
        }
    }

    private ManagedCasterState state() {
        return ManagedCasterState.of(mob);
    }

    /**
     * Resolve the live hostile combat target without ever writing host targets (A12 / R10):
     * MCA guards read {@code MemoryModuleType.ATTACK_TARGET} (and verified vanilla fallback) via
     * {@link HostPolicyHooks.McaHook#resolveGuardCombatTarget}; non-MCA mobs read {@code mob.getTarget()}.
     */
    private LivingEntity resolveHostileTarget() {
        if (ActorPolicy.classify(mob) == ActorPolicy.SubjectClass.MCA_RESIDENT) {
            return HostPolicyHooks.mca()
                    .filter(HostPolicyHooks.McaHook::isOperational)
                    .map(h -> h.resolveGuardCombatTarget(mob))
                    .filter(LivingEntity::isAlive)
                    .orElse(null);
        }
        LivingEntity t = mob.getTarget();
        return (t != null && t.isAlive()) ? t : null;
    }

    @Override
    public boolean canUse() {
        ManagedCasterState state = state();
        state.heartbeat(mob.tickCount);
        state.updateStationary(mob.getDeltaMovement().horizontalDistanceSqr());
        if (spells.isEmpty()) {
            return false;
        }
        ServerContext ctx = ServerContext.current();
        if (ctx != null && ctx.leases().isBusy(mob.getUUID(), ctx.overworldGameTime())) {
            return false;
        }

        LivingEntity hostile = resolveHostileTarget();
        boolean outOfCombat = hostile == null;
        if (state.idleScheduled() && !outOfCombat) {
            state.pullDecisionForward(mob.tickCount + combatInterval());
        }
        if (mob.tickCount < state.nextDecisionTick() || !canCastInCurrentState(outOfCombat)) {
            return false;
        }
        if (outOfCombat) {
            if (!SpellEligibility.outOfCombatPathOpen(
                    hasSupportSpell, MagicNpcsConfig.SUPPORT_OUT_OF_COMBAT.get())) {
                return false;
            }
            scheduleNextDecision(idleInterval());
        } else if (loadout.nativeAttack() == NativeAttackPolicy.YIELD
                && AttackGoals.anyNativeAttackRunning(mob)) {
            scheduleNextDecision(combatInterval());
            return false;
        }

        Selection pick = choose(hostile);
        if (pick == null) {
            scheduleNextDecision(outOfCombat ? idleInterval() : combatInterval());
            return false;
        }
        // Single chance roll per decision; a failed priority roll consumes the decision without falling through (§6 R07).
        if (mob.getRandom().nextDouble() >= resolveCastChance(pick.resolved().entry())) {
            scheduleNextDecision(outOfCombat ? idleInterval() : combatInterval());
            return false;
        }
        this.chosen = pick;
        return true;
    }

    @Override
    public boolean canContinueToUse() {
        if (chosen == null) {
            return false;
        }
        if (session != null && session.isRunning()) {
            return true;
        }
        return windupRemaining > 0 && windupTargetValid() == null;
    }

    private boolean canCastInCurrentState(boolean supportOnly) {
        return stateBlocker(supportOnly) == null;
    }

    String stateBlocker() {
        return stateBlocker(false);
    }

    String stateBlocker(boolean supportOnly) {
        if (!MagicNpcsConfig.ENABLE_SPELLCASTING.get()) {
            return "general.enableSpellcasting is false (master switch)";
        }
        if (!mob.isAlive() || mob.isRemoved() || mob.isDeadOrDying()) {
            return "the mob is dead or being removed";
        }
        if (mob.isSleeping()) {
            return "the mob is sleeping";
        }
        if (mob.isNoAi()) {
            return "the mob has NoAI set";
        }
        if (MagicNpcsConfig.PEACEFUL_DISABLES_CASTING.get() && mob.level().getDifficulty() == Difficulty.PEACEFUL) {
            return "difficulty is Peaceful and balance.peacefulDisablesCasting is on";
        }
        ActorPolicy.EligibilityVerdict elig = ActorPolicy.checkEligibility(mob, true);
        if (!elig.allowed()) {
            return elig.detail();
        }
        boolean adapterAllows = supportOnly ? adapter().canSupportCastNow(mob) : adapter().canCastNow(mob);
        if (!adapterAllows) {
            return "the " + AttackGoals.simpleName(adapter().getClass())
                    + " adapter is blocking casting (e.g. a passive/hold/sitting state)";
        }
        if (!MagicNpcsConfig.REQUIRE_SPELL_FOCUS.get() || IronsBridge.holdsSpellFocus(mob)) {
            return null;
        }
        if (MagicNpcsConfig.SCHOOLS_SCHOOL_AWARE_FOCUS.get()) {
            ResourceLocation school = SchoolData.getSchool(mob);
            if (school != null && IronsBridge.holdsSchoolFocus(mob, school)) {
                return null;
            }
        }
        return "equipment.requireSpellFocus is on and the mob holds no item in #magicnpcs:spell_focuses";
    }

    public boolean isStale() {
        return builtForGeneration != LoadoutManager.generation();
    }

    public int builtForGeneration() {
        return builtForGeneration;
    }

    @Override
    public void start() {
        if (chosen == null) {
            return;
        }
        // Phase 2: Reserve per-actor lease (and recipient claim for ALLY) for the wind-up!
        ServerContext ctx = ServerContext.current();
        if (ctx != null) {
            ActionLease.EffectFamily family = RecipientPolicy.effectFamilyFor(
                    chosen.resolved().canonicalId(), chosen.intent());
            UUID recipientUuid = (chosen.intent() == CastIntent.ALLY && chosen.recipient() != null)
                    ? chosen.recipient().getUUID() : null;
            long ttl = Math.max(40L, chosen.windup() + resolveCastTime(chosen.resolved()) + 40L);
            windupLease = ctx.leases().tryAcquire(mob.getUUID(), ActionLease.OwnerKind.AI_CAST,
                    ctx.overworldGameTime(), ttl, recipientUuid, family);
            if (windupLease == null) {
                endAttempt();
                return;
            }
        }

        int windup = chosen.windup();
        if (windup <= 0) {
            beginCast();
            return;
        }
        if ((chosen.intent() == CastIntent.ATTACK || chosen.intent() == CastIntent.ALLY)
                && chosen.recipient() != null) {
            mob.getLookControl().setLookAt(chosen.recipient(), 30.0F, 30.0F);
        }
        windupRemaining = windup + 1;
        if (chosen.lesson() != null && chosen.lesson().action() == LessonAction.CLEAR_SHOT) {
            // §6 R07: Clear shot requires two clear checks at least 4 ticks apart!
            clearShotSecondCheckAt = mob.tickCount + 4;
            clearShotSecondCheckPassed = false;
        } else {
            clearShotSecondCheckAt = -1;
            clearShotSecondCheckPassed = true;
        }
        // Play telegraph for combat casts and ally support with explicit tell (not out-of-combat self heals, ADR 0005).
        if (chosen.hostileContext() != null || chosen.intent() == CastIntent.ATTACK
                || (chosen.intent() == CastIntent.ALLY && windup > 0)) {
            glowApplied = Telegraphs.play(mob,
                    IronsBridge.telegraphFor(chosen.resolved().spell(),
                            effectiveLevel(chosen.resolved()), chosen.safetyRadius()),
                    chosen.safetyRadius());
        }
    }

    @Override
    public boolean requiresUpdateEveryTick() {
        return true;
    }

    @Override
    public void tick() {
        ManagedCasterState state = state();
        state.heartbeat(mob.tickCount);
        state.updateStationary(mob.getDeltaMovement().horizontalDistanceSqr());
        if (chosen == null) {
            return;
        }
        if (session != null) {
            tickSession();
            return;
        }
        ServerContext ctx = ServerContext.current();
        if (ctx != null && windupLease != null) {
            ctx.leases().renew(windupLease, ctx.overworldGameTime(), 40L);
        }
        if ((chosen.intent() == CastIntent.ATTACK || chosen.intent() == CastIntent.ALLY)
                && chosen.recipient() != null) {
            mob.getLookControl().setLookAt(chosen.recipient(), 30.0F, 30.0F);
        }
        // Second line-of-fire verification for clear_shot (>= 4 ticks after start, §6 R07).
        if (clearShotSecondCheckAt >= 0 && !clearShotSecondCheckPassed && mob.tickCount >= clearShotSecondCheckAt) {
            LineOfFire.Scan scan = LineOfFire.scan(mob, chosen.recipient(), chosen.safetyRadius(), adapter());
            if (!scan.clearAt(chosen.safetyRadius(), SpellCompat.geometryOf(chosen.resolved().spell()))) {
                recordSafetyBackoff();
                endAttempt();
                return;
            }
            clearShotSecondCheckPassed = true;
        }
        if (--windupRemaining <= 0) {
            beginCast();
        }
    }

    private void tickSession() {
        boolean supportIntent = chosen.intent().isSupport();
        String blocker = stateBlocker(supportIntent);
        if (blocker != null) {
            session.cancel(MobCastSession.CancelReason.CASTER_UNAVAILABLE);
            endAttempt();
            return;
        }
        MobCastSession.CancelReason invalid = windupTargetValid();
        if (invalid != null) {
            session.cancel(invalid);
            endAttempt();
            return;
        }
        if (session.spellWantsToStop()) {
            session.cancel(MobCastSession.CancelReason.SPELL_ASKED_TO_STOP);
            endAttempt();
            return;
        }
        // Session enforces immutable recipient UUID internally; only pass live reference if unchanged.
        if (chosen.intent() == CastIntent.ATTACK || chosen.intent() == CastIntent.ALLY) {
            session.retarget(chosen.recipient());
        }
        if (!session.tick()) {
            endAttempt();
        }
    }

    @Override
    public void stop() {
        if (session != null && session.isRunning()) {
            session.cancel(MobCastSession.CancelReason.GOAL_STOPPED);
        } else if (MagicNpcsConfig.debugLogging() && chosen != null && windupRemaining > 0) {
            MagicNpcs.LOGGER.info("[windup] {} interrupted casting {} with {} ticks left",
                    EntityType.getKey(mob.getType()), chosen.resolved().entry().spell(), windupRemaining);
        }
        endAttempt();
    }

    /** Terminate any live AI cast or windup lease when the caster unloads or dies. */
    void cancelForUnloadOrDeath() {
        if (session != null && session.isRunning()) {
            session.cancel(MobCastSession.CancelReason.CASTER_UNAVAILABLE);
        }
        endAttempt();
    }

    private void beginCast() {
        boolean wasOutOfCombat = chosen.hostileContext() == null && chosen.intent().isSupport();
        // For Clear shot with windup < 4, ensure the second check didn't somehow get skipped.
        if (chosen.lesson() != null && chosen.lesson().action() == LessonAction.CLEAR_SHOT
                && !clearShotSecondCheckPassed) {
            LineOfFire.Scan scan = LineOfFire.scan(mob, chosen.recipient(), chosen.safetyRadius(), adapter());
            if (!scan.clearAt(chosen.safetyRadius(), SpellCompat.geometryOf(chosen.resolved().spell()))) {
                recordSafetyBackoff();
                endAttempt();
                return;
            }
        }

        long expectedRevision = state().catalogGeneration();
        String lessonKey = chosen.lesson() != null ? chosen.lesson().action().actionId() : null;
        CastRequest request = CastRequest.ofIntent(
                mob,
                chosen.intent(),
                chosen.recipient(),
                chosen.hostileContext(),
                chosen.resolved().spell(),
                chosen.resolved().entry().spell(),
                effectiveLevel(chosen.resolved()),
                MagicNpcCastEvent.CastSource.AI,
                chosen.resolved().entry(),
                chosen.safetyRadius(),
                expectedRevision,
                lessonKey);

        CastCoordinator.Outcome outcome;
        try {
            outcome = CastCoordinator.accept(
                    request,
                    windupLease,
                    resolveCastTime(chosen.resolved()),
                    resolveCooldown(chosen.resolved()),
                    chosen.lessonCooldown());
        } catch (RuntimeException | LinkageError ex) {
            endAttempt();
            throw ex;
        }

        if (!outcome.accepted()) {
            if (MagicNpcsConfig.debugLogging()) {
                MagicNpcs.LOGGER.info("[cast] {} abandoned {} at commit: {} ({})",
                        EntityType.getKey(mob.getType()), chosen.resolved().entry().spell(),
                        outcome.problem(), outcome.detail());
            }
            if (outcome.problem() == CastRequestValidator.Problem.LANE_BLOCKED
                    || outcome.problem() == CastRequestValidator.Problem.TARGET_PROTECTED
                    || outcome.problem() == CastRequestValidator.Problem.TARGET_NOT_VISIBLE) {
                recordSafetyBackoff();
            } else {
                scheduleNextDecision(wasOutOfCombat ? idleInterval() : combatInterval());
            }
            endAttempt();
            return;
        }

        // Session now owns the lease; clear our local reference so endAttempt() won't double-release it.
        windupLease = null;
        session = outcome.session();
        mob.swing(InteractionHand.MAIN_HAND);
        scheduleNextDecision(wasOutOfCombat ? idleInterval() : combatInterval());
        tickSession();
    }

    private void recordSafetyBackoff() {
        long now = ManagedCasterState.gameTime(mob);
        state().recordSafetyBlock(now);
        scheduleNextDecision((int) Math.max(SAFETY_BLOCK_BACKOFF_TICKS, combatInterval()));
    }

    private void endAttempt() {
        if (glowApplied) {
            Telegraphs.clearGlow(mob);
            glowApplied = false;
        }
        if (windupLease != null) {
            ServerContext ctx = ServerContext.current();
            if (ctx != null) {
                ctx.leases().release(windupLease);
            }
            windupLease = null;
        }
        if (chosen != null) {
            boolean wasIdle = chosen.hostileContext() == null && chosen.intent().isSupport();
            scheduleNextDecision(wasIdle ? idleInterval() : combatInterval());
        }
        this.session = null;
        this.chosen = null;
        this.windupRemaining = 0;
        this.clearShotSecondCheckAt = -1;
        this.clearShotSecondCheckPassed = false;
    }

    private MobCastSession.CancelReason windupTargetValid() {
        if (!mob.isAlive() || mob.isNoAi() || mob.isSleeping()) {
            return MobCastSession.CancelReason.CASTER_UNAVAILABLE;
        }
        if (!ActorPolicy.checkEligibility(mob, true).allowed()) {
            return MobCastSession.CancelReason.ADAPTER_REFUSED;
        }
        CastIntent intent = chosen.intent();
        if (intent == CastIntent.SELF || intent == CastIntent.SELF_AREA) {
            if (!adapter().canSupportCastNow(mob)) {
                return MobCastSession.CancelReason.ADAPTER_REFUSED;
            }
            return null;
        }
        LivingEntity rec = chosen.recipient();
        if (rec == null || !rec.isAlive() || rec.isRemoved() || rec.level() != mob.level()) {
            return MobCastSession.CancelReason.TARGET_LOST;
        }
        if (intent == CastIntent.ALLY) {
            if (!adapter().canSupportCastNow(mob)) {
                return MobCastSession.CancelReason.ADAPTER_REFUSED;
            }
            double maxR = chosen.maxRange();
            if (mob.distanceToSqr(rec) > maxR * maxR) {
                return MobCastSession.CancelReason.TARGET_OUT_OF_RANGE;
            }
            if (!mob.getSensing().hasLineOfSight(rec)) {
                return MobCastSession.CancelReason.TARGET_NOT_VISIBLE;
            }
            return null;
        }
        // ATTACK
        if (!adapter().canCastNow(mob)) {
            return MobCastSession.CancelReason.ADAPTER_REFUSED;
        }
        if (ActorPolicy.classify(mob) == ActorPolicy.SubjectClass.MCA_RESIDENT) {
            LivingEntity liveHostTarget = resolveHostileTarget();
            if (liveHostTarget != rec) {
                return MobCastSession.CancelReason.TARGET_LOST;
            }
        }
        if (!adapter().canCastAt(mob, rec)) {
            return MobCastSession.CancelReason.TARGET_LOST;
        }
        if (HostPolicyHooks.mobCompat().map(h -> h.isSurrendered(mob) || h.isCalmlySurrendered(mob)
                || h.isSurrendered(rec) || h.isCalmlySurrendered(rec)).orElse(false)) {
            return MobCastSession.CancelReason.SAFETY_REVOKED;
        }
        double maxR = chosen.maxRange();
        if (mob.distanceToSqr(rec) > maxR * maxR) {
            return MobCastSession.CancelReason.TARGET_OUT_OF_RANGE;
        }
        if (MagicNpcsConfig.REQUIRE_LINE_OF_SIGHT.get() && !mob.getSensing().hasLineOfSight(rec)) {
            return MobCastSession.CancelReason.TARGET_NOT_VISIBLE;
        }
        return null;
    }

    /**
     * Implement exact §7 R05 selection priority:
     * 1. Self rescue (&le;25%) -> 2. Ally rescue (&le;25%) -> 3. Active magical lesson -> 4. Ordinary entries.
     */
    private Selection choose(LivingEntity hostile) {
        ManagedCasterState state = state();
        NpcAdapter npcAdapter = adapter();
        long now = ManagedCasterState.gameTime(mob);
        LoadoutPhase activePhase = updateActivePhase(state, hostile, npcAdapter);
        if (isSharedRecoveryActive(state, now)) {
            return null;
        }
        boolean outOfCombat = hostile == null;
        String activePhaseId = activePhase == null ? null : activePhase.id();
        boolean passiveSelfOnly = npcAdapter.isPassiveSelfRescueOnly(mob);
        boolean reactive = MagicNpcsConfig.REACTIVE_CASTING_ENABLED.get();

        // Check active compatible magical lesson (if any).
        ActiveLesson activeLesson = resolveActiveLesson();

        // Save a little mana (SECOND_WIND): reserve cost of one Heal while healthy against discretionary AI attacks.
        int reservedManaForSecondWind = computeSecondWindReserve(activeLesson);

        // --- Priority 1: Self rescue at <= 25% HP ------------------------------------------------
        double selfHpRatio = RecipientEligibility.healthRatio(mob);
        if (selfHpRatio <= EMERGENCY_HP_THRESHOLD && mob.getHealth() < mob.getMaxHealth()) {
            Selection selfRescue = pickSelfRescue(hostile, npcAdapter, reactive, state, now, activeLesson, activePhaseId);
            if (selfRescue != null) {
                return selfRescue;
            }
        }

        // --- Priority 2: Ally rescue at <= 25% HP ------------------------------------------------
        if (!passiveSelfOnly) {
            Selection allyRescue = pickAllyRescue(hostile, npcAdapter, reactive, state, now, activeLesson, activePhaseId);
            if (allyRescue != null) {
                return allyRescue;
            }
        }

        // --- Priority 3: Active magical lesson trigger -------------------------------------------
        if (activeLesson != null) {
            Selection lessonPick = evaluateLessonTrigger(activeLesson, hostile, npcAdapter, reactive,
                    state, now, passiveSelfOnly, activePhaseId);
            if (lessonPick != null) {
                return lessonPick;
            }
        }

        // --- Priority 4: Ordinary eligible entries (excluding the lesson-reserved spell) ---------
        return pickOrdinary(hostile, outOfCombat, npcAdapter, reactive, state, now,
                passiveSelfOnly, activeLesson, reservedManaForSecondWind, activePhaseId);
    }

    /**
     * Evaluate declarative encounter phases deterministically at decision time (never mid-channel,
     * never resetting mana or cooldowns). Clears {@code once} latches only when out of combat at full HP.
     */
    private LoadoutPhase updateActivePhase(ManagedCasterState state, LivingEntity hostile, NpcAdapter npcAdapter) {
        List<LoadoutPhase> phases = loadout.phases();
        if (phases == null || phases.isEmpty()) {
            return null;
        }
        if (hostile == null && mob.getHealth() >= mob.getMaxHealth() * 0.99F) {
            state.clearDurableLatchedPhases(mob);
        }
        java.util.Set<String> validIds = new java.util.HashSet<>(phases.size());
        for (LoadoutPhase p : phases) {
            validIds.add(p.id());
        }
        state.retainDurableLatchedPhases(mob, validIds);
        LoadoutPhase winner = LoadoutPhase.resolveLive(
                phases, state.activePhaseId(), state.latchedPhases(), mob, hostile, npcAdapter);
        state.setActivePhaseId(winner == null ? null : winner.id());
        if (winner != null && winner.once()) {
            state.latchDurablePhase(mob, winner.id());
        }
        return winner;
    }

    /** Return the currently active {@link LoadoutPhase} from managed state (without mutating state). */
    public LoadoutPhase activePhase() {
        List<LoadoutPhase> phases = loadout.phases();
        if (phases == null || phases.isEmpty()) {
            return null;
        }
        ManagedCasterState st = ManagedCasterState.peek(mob);
        String id = st == null ? null : st.activePhaseId();
        if (id == null) {
            return null;
        }
        for (LoadoutPhase p : phases) {
            if (id.equals(p.id())) {
                return p;
            }
        }
        return null;
    }

    private static boolean matchesActivePhase(LoadoutEntry entry, String activePhaseId) {
        return entry.phase() == null || entry.phase().equals(activePhaseId);
    }

    private ActiveLesson resolveActiveLesson() {
        if (!(mob.level() instanceof ServerLevel sl)) {
            return null;
        }
        FieldRecords records = FieldRecords.get(sl);
        if (records == null) {
            return null;
        }
        FieldRecords.ActorRecord ar = records.peekActor(mob.getUUID());
        if (ar == null || ar.equippedLesson() == null) {
            return null;
        }
        LessonDefinition def = TrainingCatalog.current().lesson(ar.equippedLesson());
        if (def == null || !def.isMagical() || def.spell() == null) {
            return null;
        }
        // Check matching installed entry & compatibility (stricter range intersection must be non-empty).
        for (Resolved r : spells) {
            if (!r.canonicalId().equals(def.spell())) {
                continue;
            }
            if (r.intent() != def.action().intent()) {
                continue;
            }
            double minR = Math.max(r.entry().minRange(), def.minRange());
            double maxR = def.action().supportsRange()
                    ? Math.min(r.intent() == CastIntent.ALLY ? r.entry().effectiveAllyRadius() : r.entry().maxRange(),
                            def.range())
                    : r.entry().maxRange();
            if (def.action().supportsRange() && minR > maxR) {
                return null; // empty intersection -> lesson suspended
            }
            double safety = def.safetyRadius() != null
                    ? Math.max(r.entry().safetyRadius(), def.safetyRadius()) : r.entry().safetyRadius();
            int windup = def.windup() != null
                    ? Math.max(resolveWindup(r), def.windup()) : resolveWindup(r);
            return new ActiveLesson(def, r, minR, maxR, safety, windup);
        }
        return null;
    }

    private int computeSecondWindReserve(ActiveLesson active) {
        if (active == null || active.def().action() != LessonAction.SECOND_WIND) {
            return 0;
        }
        double threshold = active.def().effectiveThreshold();
        if (RecipientEligibility.healthRatio(mob) <= threshold) {
            return 0; // no longer healthy -> allow spending mana
        }
        int cost = SpellCompat.manaCost(active.resolved().spell(), effectiveLevel(active.resolved()));
        return cost == Integer.MAX_VALUE ? 0 : cost;
    }

    private Selection pickSelfRescue(LivingEntity hostile, NpcAdapter npcAdapter, boolean reactive,
                                     ManagedCasterState state, long now, ActiveLesson activeLesson,
                                     String activePhaseId) {
        // Prefer actual heal spells first, then other self-support entries in stable entry order.
        Selection fallback = null;
        for (Resolved r : spells) {
            if (r.intent() != CastIntent.SELF && r.intent() != CastIntent.SELF_AREA) {
                continue;
            }
            if (!matchesActivePhase(r.entry(), activePhaseId)) {
                continue;
            }
            if (!isEntryReadyAndAffordable(r, state, now, 0)) {
                continue;
            }
            if (r.canonicalId().equals(OAKSKIN_SPELL_ID) && hasOakskinEffect(mob)) {
                continue;
            }
            if (!passesAuthoredCondition(r.entry(), hostile, npcAdapter, reactive)) {
                continue;
            }
            if (r.intent() == CastIntent.SELF_AREA) {
                RecipientPolicy.Rule rule = RecipientPolicy.ruleFor(r.canonicalId());
                double areaR = rule.conservativeAreaRadius() > 0.0D ? rule.conservativeAreaRadius() : 4.0D;
                if (!LineOfFire.isAreaClearForSupport(mob, mob, areaR, npcAdapter)) {
                    continue;
                }
            }
            LessonDefinition matchedLesson = (activeLesson != null && activeLesson.resolved() == r)
                    ? activeLesson.def() : null;
            Selection sel = new Selection(r, r.intent(), null, hostile, matchedLesson,
                    resolveWindup(r), r.entry().safetyRadius(), r.entry().maxRange(),
                    matchedLesson != null ? matchedLesson.cooldown() : 0L);
            if (r.canonicalId().equals(HEAL_SPELL_ID) || r.canonicalId().equals(GREATER_HEAL_SPELL_ID)) {
                return sel;
            }
            if (fallback == null) {
                fallback = sel;
            }
        }
        return fallback;
    }

    private Selection pickAllyRescue(LivingEntity hostile, NpcAdapter npcAdapter, boolean reactive,
                                     ManagedCasterState state, long now, ActiveLesson activeLesson,
                                     String activePhaseId) {
        Selection best = null;
        double bestHp = Double.MAX_VALUE;
        for (Resolved r : spells) {
            if (r.intent() != CastIntent.ALLY) {
                continue;
            }
            if (!matchesActivePhase(r.entry(), activePhaseId)) {
                continue;
            }
            RecipientPolicy.Rule rule = RecipientPolicy.ruleFor(r.canonicalId());
            if (rule.classification() == RecipientPolicy.Classification.SELF_OR_EXPLICIT_ALLY) {
                continue; // Haste is a buff, not an HP emergency rescue
            }
            if (!isEntryReadyAndAffordable(r, state, now, 0)) {
                continue;
            }
            if (!passesAuthoredCondition(r.entry(), hostile, npcAdapter, reactive)) {
                continue;
            }
            double minR = r.entry().minRange();
            double maxR = r.entry().effectiveAllyRadius();
            RecipientEligibility.ScanResult scan = RecipientEligibility.findBestRecipient(
                    mob, RecipientEligibility.CareKind.ALLY_HEAL_SPELL, minR, maxR,
                    EMERGENCY_HP_THRESHOLD, 0.0D, false, false, false, ActionLease.EffectFamily.HEAL);
            if (scan.best() == null) {
                continue;
            }
            if (rule.classification() == RecipientPolicy.Classification.ALLY_AREA_FIELD) {
                double areaR = rule.conservativeAreaRadius() > 0.0D ? rule.conservativeAreaRadius() : 4.0D;
                if (!LineOfFire.isAreaClearForSupport(mob, scan.best(), areaR, npcAdapter)) {
                    continue;
                }
            }
            double hp = RecipientEligibility.healthRatio(scan.best());
            if (best == null || hp < bestHp) {
                bestHp = hp;
                LessonDefinition matchedLesson = (activeLesson != null && activeLesson.resolved() == r)
                        ? activeLesson.def() : null;
                best = new Selection(r, CastIntent.ALLY, scan.best(), hostile, matchedLesson,
                        resolveWindup(r), r.entry().safetyRadius(), maxR,
                        matchedLesson != null ? matchedLesson.cooldown() : 0L);
            }
        }
        return best;
    }

    private Selection evaluateLessonTrigger(ActiveLesson active, LivingEntity hostile, NpcAdapter npcAdapter,
                                            boolean reactive, ManagedCasterState state, long now,
                                            boolean passiveSelfOnly, String activePhaseId) {
        LessonDefinition def = active.def();
        Resolved r = active.resolved();
        if (!matchesActivePhase(r.entry(), activePhaseId)) {
            return null;
        }
        if (!isEntryReadyAndAffordable(r, state, now, 0)) {
            return null;
        }
        if (isActionCooldownActive(def.action().actionId(), now)) {
            return null;
        }
        if (!passesAuthoredCondition(r.entry(), hostile, npcAdapter, reactive)) {
            return null;
        }

        double selfHpRatio = RecipientEligibility.healthRatio(mob);
        return switch (def.action()) {
            case SECOND_WIND -> {
                if (selfHpRatio <= def.effectiveThreshold() && mob.getHealth() < mob.getMaxHealth()) {
                    yield new Selection(r, CastIntent.SELF, null, hostile, def,
                            active.windup(), active.safety(), active.maxRange(), def.cooldown());
                }
                yield null;
            }
            case BARK_GUARD -> {
                if (selfHpRatio <= def.effectiveThreshold()
                        && wasHurtByLivingRecently(state, now, 60L)
                        && !hasOakskinEffect(mob)) {
                    yield new Selection(r, CastIntent.SELF, null, hostile, def,
                            active.windup(), active.safety(), active.maxRange(), def.cooldown());
                }
                yield null;
            }
            case HELPING_HAND -> {
                if (passiveSelfOnly) {
                    yield null;
                }
                double infirmaryBonus = (ActorPolicy.classify(mob) == ActorPolicy.SubjectClass.MCA_RESIDENT
                        && HostPolicyHooks.mca().map(h -> h.isOperational() && h.homeHasBuilding(mob, "infirmary")).orElse(false))
                        ? 0.10D : 0.0D;
                RecipientEligibility.ScanResult scan = RecipientEligibility.findBestRecipient(
                        mob, RecipientEligibility.CareKind.ALLY_HEAL_SPELL,
                        active.minRange(), active.maxRange(), def.effectiveThreshold(),
                        infirmaryBonus, false, true, false, ActionLease.EffectFamily.HEAL);
                if (scan.best() == null) {
                    yield null;
                }
                yield new Selection(r, CastIntent.ALLY, scan.best(), hostile, def,
                        active.windup(), active.safety(), active.maxRange(), def.cooldown());
            }
            case CLEAR_SHOT -> {
                if (passiveSelfOnly || hostile == null || !canAttackHostile(hostile, npcAdapter)) {
                    yield null;
                }
                if (state.stationaryTicks() < 4 && !npcAdapter.isHoldingPosition(mob)) {
                    yield null;
                }
                if (!checkAttackGeometry(hostile, active.minRange(), active.maxRange(),
                        Math.max(1.5D, active.safety()), r.spell(), npcAdapter)) {
                    yield null;
                }
                yield new Selection(r, CastIntent.ATTACK, hostile, hostile, def,
                        Math.max(10, active.windup()), Math.max(1.5D, active.safety()),
                        active.maxRange(), def.cooldown());
            }
            case MARK_THREAT -> {
                if (passiveSelfOnly || hostile == null || !canAttackHostile(hostile, npcAdapter)) {
                    yield null;
                }
                if (!isTargetingProtectedAllyOtherThanSelf(hostile, npcAdapter)) {
                    yield null;
                }
                if (!checkAttackGeometry(hostile, active.minRange(), active.maxRange(),
                        Math.max(1.5D, active.safety()), r.spell(), npcAdapter)) {
                    yield null;
                }
                yield new Selection(r, CastIntent.ATTACK, hostile, hostile, def,
                        Math.max(12, active.windup()), Math.max(1.5D, active.safety()),
                        active.maxRange(), def.cooldown());
            }
            case COLD_RETREAT -> {
                if (passiveSelfOnly || hostile == null || !canAttackHostile(hostile, npcAdapter)) {
                    yield null;
                }
                if (selfHpRatio > def.effectiveThreshold() || !isPursuingSelf(hostile)) {
                    yield null;
                }
                if (!checkAttackGeometry(hostile, active.minRange(), active.maxRange(),
                        Math.max(1.5D, active.safety()), r.spell(), npcAdapter)) {
                    yield null;
                }
                yield new Selection(r, CastIntent.ATTACK, hostile, hostile, def,
                        Math.max(8, active.windup()), Math.max(1.5D, active.safety()),
                        active.maxRange(), def.cooldown());
            }
            default -> null;
        };
    }

    private Selection pickOrdinary(LivingEntity hostile, boolean outOfCombat, NpcAdapter npcAdapter,
                                   boolean reactive, ManagedCasterState state, long now,
                                   boolean passiveSelfOnly, ActiveLesson activeLesson,
                                   int reservedManaForSecondWind, String activePhaseId) {
        double distSqr = outOfCombat ? 0.0D : mob.distanceToSqr(hostile);
        boolean hurt = mob.getHealth() < mob.getMaxHealth() * MagicNpcsConfig.SUPPORT_HEALTH_THRESHOLD.get();
        boolean canAttackTarget = !outOfCombat && !passiveSelfOnly && canAttackHostile(hostile, npcAdapter);
        boolean lineOfSightOk = !outOfCombat && (!MagicNpcsConfig.REQUIRE_LINE_OF_SIGHT.get()
                || mob.getSensing().hasLineOfSight(hostile));

        boolean hasInfirmary = ActorPolicy.classify(mob) == ActorPolicy.SubjectClass.MCA_RESIDENT
                && HostPolicyHooks.mca().map(h -> h.isOperational() && h.homeHasBuilding(mob, "infirmary")).orElse(false);

        List<Selection> candidates = new ArrayList<>();
        List<Boolean> matched = new ArrayList<>();
        double maxSafety = 0.0D;
        boolean anyAttack = false;

        for (Resolved r : spells) {
            // Active magical lesson reserves its specific spell against ordinary AI selection (§6 R07).
            if (activeLesson != null && activeLesson.resolved() == r) {
                continue;
            }
            LoadoutEntry e = r.entry();
            if (!matchesActivePhase(e, activePhaseId)) {
                continue;
            }
            int manaReserve = (r.intent() == CastIntent.ATTACK) ? reservedManaForSecondWind : 0;
            if (!isEntryReadyAndAffordable(r, state, now, manaReserve)) {
                continue;
            }

            if (r.intent() == CastIntent.ATTACK) {
                if (outOfCombat || !canAttackTarget || !lineOfSightOk) {
                    continue;
                }
                if (isGuardRecoveryActive(now)) {
                    continue;
                }
                boolean inRange = distSqr >= e.minRange() * e.minRange()
                        && distSqr <= e.maxRange() * e.maxRange();
                CastCondition cond = reactive ? e.condition() : null;
                SpellEligibility.Verdict v = SpellEligibility.roleGate(
                        LoadoutEntry.Role.ATTACK, false, hurt, cond, () -> cond.evaluate(mob, hostile, npcAdapter),
                        true, inRange, true);
                if (v == SpellEligibility.Verdict.SKIP) {
                    continue;
                }
                anyAttack = true;
                maxSafety = Math.max(maxSafety, e.safetyRadius());
                candidates.add(new Selection(r, CastIntent.ATTACK, hostile, hostile, null,
                        resolveWindup(r), e.safetyRadius(), e.maxRange(), 0L));
                matched.add(v == SpellEligibility.Verdict.ELIGIBLE_CONDITION_MATCHED);
            } else if (r.intent() == CastIntent.SELF || r.intent() == CastIntent.SELF_AREA) {
                boolean condMatched = false;
                if (e.residentTrigger() == LoadoutEntry.ResidentTrigger.WOUNDED_SELF) {
                    double selfThresh = e.selfThreshold() != null ? e.selfThreshold() : 0.5D;
                    if (RecipientEligibility.healthRatio(mob) > selfThresh
                            || mob.getHealth() >= mob.getMaxHealth()) {
                        continue;
                    }
                    if (!passesAuthoredCondition(e, hostile, npcAdapter, reactive)) {
                        continue;
                    }
                } else if (e.residentTrigger() == LoadoutEntry.ResidentTrigger.INJURED_RECENTLY) {
                    double selfThresh = e.selfThreshold() != null ? e.selfThreshold() : 0.5D;
                    if (RecipientEligibility.healthRatio(mob) > selfThresh
                            || !wasHurtByLivingRecently(state, now, 60L)) {
                        continue;
                    }
                    if (r.canonicalId().equals(OAKSKIN_SPELL_ID) && hasOakskinEffect(mob)) {
                        continue;
                    }
                    if (!passesAuthoredCondition(e, hostile, npcAdapter, reactive)) {
                        continue;
                    }
                } else {
                    CastCondition cond = reactive ? e.condition() : null;
                    SpellEligibility.Verdict v = SpellEligibility.roleGate(
                            LoadoutEntry.Role.SUPPORT, outOfCombat, hurt, cond,
                            () -> cond.evaluate(mob, hostile, npcAdapter),
                            false, false, false);
                    if (v == SpellEligibility.Verdict.SKIP) {
                        continue;
                    }
                    if (r.canonicalId().equals(OAKSKIN_SPELL_ID) && hasOakskinEffect(mob)) {
                        continue;
                    }
                    condMatched = v == SpellEligibility.Verdict.ELIGIBLE_CONDITION_MATCHED;
                }
                if (r.intent() == CastIntent.SELF_AREA) {
                    RecipientPolicy.Rule rule = RecipientPolicy.ruleFor(r.canonicalId());
                    double areaR = rule.conservativeAreaRadius() > 0.0D ? rule.conservativeAreaRadius() : 4.0D;
                    if (!LineOfFire.isAreaClearForSupport(mob, mob, areaR, npcAdapter)) {
                        continue;
                    }
                }
                candidates.add(new Selection(r, r.intent(), null, hostile, null,
                        resolveWindup(r), e.safetyRadius(), e.maxRange(), 0L));
                matched.add(condMatched);
            } else if (r.intent() == CastIntent.ALLY) {
                if (passiveSelfOnly) {
                    continue;
                }
                if (!passesAuthoredCondition(e, hostile, npcAdapter, reactive)) {
                    continue;
                }
                RecipientPolicy.Rule rule = RecipientPolicy.ruleFor(r.canonicalId());
                boolean isBuff = rule.classification() == RecipientPolicy.Classification.SELF_OR_EXPLICIT_ALLY;
                RecipientEligibility.CareKind careKind = isBuff
                        ? RecipientEligibility.CareKind.ALLY_BUFF_SPELL
                        : RecipientEligibility.CareKind.ALLY_HEAL_SPELL;
                double baseThreshold = isBuff ? 1.0D : e.effectiveRecipientHealthAtMost();
                double infirmaryBonus = (!isBuff && hasInfirmary) ? 0.10D : 0.0D;
                double maxR = e.effectiveAllyRadius();
                RecipientEligibility.ScanResult scan = RecipientEligibility.findBestRecipient(
                        mob, careKind, e.minRange(), maxR, baseThreshold, infirmaryBonus,
                        false, false, false,
                        isBuff ? ActionLease.EffectFamily.BUFF : ActionLease.EffectFamily.HEAL);
                if (scan.best() == null) {
                    continue;
                }
                if (rule.classification() == RecipientPolicy.Classification.ALLY_AREA_FIELD) {
                    double areaR = rule.conservativeAreaRadius() > 0.0D ? rule.conservativeAreaRadius() : 4.0D;
                    if (!LineOfFire.isAreaClearForSupport(mob, scan.best(), areaR, npcAdapter)) {
                        continue;
                    }
                }
                candidates.add(new Selection(r, CastIntent.ALLY, scan.best(), hostile, null,
                        resolveWindup(r), e.safetyRadius(), maxR, 0L));
                matched.add(false);
            }
        }
        if (candidates.isEmpty()) {
            return null;
        }

        // One shared friendly-fire corridor scan for surviving ATTACK candidates (cached same-tick).
        LineOfFire.Scan scan = LineOfFire.CLEAR;
        boolean mustCheckClearance = anyAttack && MagicNpcsConfig.FRIENDLY_FIRE_CHECK.get()
                && (npcAdapter.tracksAllies() || MagicNpcsConfig.PROTECT_BYSTANDERS.get()
                || ActorPolicy.classify(mob) == ActorPolicy.SubjectClass.MCA_RESIDENT
                || ActorPolicy.classify(mob) == ActorPolicy.SubjectClass.VANILLA_VILLAGER
                || ActorPolicy.classify(mob) == ActorPolicy.SubjectClass.RECRUIT);
        if (mustCheckClearance) {
            LineOfFire.Geometry scanGeom = null;
            for (Selection sel : candidates) {
                if (sel.intent() != CastIntent.ATTACK) continue;
                LineOfFire.Geometry g = SpellCompat.geometryOf(sel.resolved().spell());
                if (scanGeom == null) {
                    scanGeom = g;
                } else if (scanGeom != g) {
                    scanGeom = LineOfFire.Geometry.CORRIDOR;
                    break;
                }
            }
            scan = LineOfFire.scanCached(mob, hostile, maxSafety, npcAdapter,
                    scanGeom == null ? LineOfFire.Geometry.CORRIDOR : scanGeom);
        }

        List<Selection> castable = new ArrayList<>(candidates.size());
        List<Long> weights = new ArrayList<>(candidates.size());
        long totalWeight = 0L;
        boolean anyBlockedBySafety = false;
        for (int i = 0; i < candidates.size(); i++) {
            Selection sel = candidates.get(i);
            LoadoutEntry e = sel.resolved().entry();
            if (sel.intent() == CastIntent.ATTACK
                    && !scan.clearAt(e.safetyRadius(), SpellCompat.geometryOf(sel.resolved().spell()))) {
                anyBlockedBySafety = true;
                continue;
            }
            long weight = Math.max(1, e.weight());
            if (Boolean.TRUE.equals(matched.get(i))) {
                weight = Math.max(1L, Math.round(weight * MagicNpcsConfig.MATCHED_CONDITION_WEIGHT_BONUS.get()));
            }
            castable.add(sel);
            weights.add(weight);
            totalWeight = saturatingAdd(totalWeight, weight);
        }
        if (castable.isEmpty()) {
            if (anyBlockedBySafety) {
                recordSafetyBackoff();
            }
            return null;
        }
        long roll = Math.floorMod(mob.getRandom().nextLong(), totalWeight);
        for (int i = 0; i < castable.size(); i++) {
            roll -= weights.get(i);
            if (roll < 0) {
                return castable.get(i);
            }
        }
        return castable.get(castable.size() - 1);
    }

    private boolean isEntryReadyAndAffordable(Resolved r, ManagedCasterState state, long now, int reserveMana) {
        if (state.spellErrorBackoffRemaining(r.canonicalId(), now) > 0L) {
            return false;
        }
        if (state.cooldownRemaining(r.canonicalId(), now) > 0L) {
            return false;
        }
        if (mob.level() instanceof ServerLevel sl) {
            FieldRecords records = FieldRecords.get(sl);
            if (records != null) {
                FieldRecords.EconomyRecord econ = records.peekEconomy(mob.getUUID());
                if (econ != null && econ.spellCooldownRemaining(r.canonicalId(), now) > 0L) {
                    return false;
                }
            }
        }
        int cost = SpellCompat.manaCost(r.spell(), effectiveLevel(r));
        if (cost == Integer.MAX_VALUE || IronsBridge.currentMana(mob) < (double) cost + reserveMana) {
            return false;
        }
        return holdsRequiredItem(r.entry());
    }

    private boolean isSharedRecoveryActive(ManagedCasterState state, long now) {
        if (state.sharedRecoveryRemaining(now) > 0L) {
            return true;
        }
        if (mob.level() instanceof ServerLevel sl) {
            FieldRecords records = FieldRecords.get(sl);
            if (records != null) {
                FieldRecords.EconomyRecord econ = records.peekEconomy(mob.getUUID());
                if (econ != null && econ.sharedRecoveryRemaining(now) > 0L) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean isActionCooldownActive(String actionKey, long now) {
        if (!(mob.level() instanceof ServerLevel sl)) {
            return false;
        }
        FieldRecords records = FieldRecords.get(sl);
        if (records == null) {
            return false;
        }
        FieldRecords.EconomyRecord econ = records.peekEconomy(mob.getUUID());
        return econ != null && econ.actionCooldownRemaining(actionKey, now) > 0L;
    }

    private boolean isGuardRecoveryActive(long now) {
        if (ActorPolicy.classify(mob) != ActorPolicy.SubjectClass.MCA_RESIDENT
                || !(mob.level() instanceof ServerLevel sl)) {
            return false;
        }
        FieldRecords records = FieldRecords.get(sl);
        if (records == null) {
            return false;
        }
        FieldRecords.EconomyRecord econ = records.peekEconomy(mob.getUUID());
        return econ != null && econ.guardRecoveryRemaining(now) > 0L;
    }

    private boolean passesAuthoredCondition(LoadoutEntry entry, LivingEntity hostile,
                                            NpcAdapter npcAdapter, boolean reactive) {
        if (!reactive || entry.condition() == null) {
            return true;
        }
        return entry.condition().evaluate(mob, hostile, npcAdapter);
    }

    private boolean canAttackHostile(LivingEntity hostile, NpcAdapter npcAdapter) {
        if (hostile == null || !hostile.isAlive() || hostile == mob) {
            return false;
        }
        if (HostPolicyHooks.mobCompat().map(h -> h.isSurrendered(mob) || h.isCalmlySurrendered(mob)
                || h.isSurrendered(hostile) || h.isCalmlySurrendered(hostile)
                || h.isProxy(hostile)).orElse(false)) {
            return false;
        }
        return npcAdapter.canCastAt(mob, hostile);
    }

    private boolean checkAttackGeometry(LivingEntity hostile, double minRange, double maxRange,
                                        double safetyRadius, AbstractSpell spell, NpcAdapter npcAdapter) {
        if (isGuardRecoveryActive(ManagedCasterState.gameTime(mob))) {
            return false;
        }
        double d2 = mob.distanceToSqr(hostile);
        if (d2 < minRange * minRange || d2 > maxRange * maxRange) {
            return false;
        }
        if (MagicNpcsConfig.REQUIRE_LINE_OF_SIGHT.get() && !mob.getSensing().hasLineOfSight(hostile)) {
            return false;
        }
        LineOfFire.Scan scan = LineOfFire.scan(mob, hostile, safetyRadius, npcAdapter);
        if (!scan.clearAt(safetyRadius, SpellCompat.geometryOf(spell))) {
            recordSafetyBackoff();
            return false;
        }
        return true;
    }

    private boolean isTargetingProtectedAllyOtherThanSelf(LivingEntity hostile, NpcAdapter npcAdapter) {
        if (!(hostile instanceof Mob hm)) {
            return false;
        }
        LivingEntity victim = hm.getTarget();
        if (victim == null || !victim.isAlive() || victim == mob) {
            return false;
        }
        return npcAdapter.isAlly(mob, victim)
                || RecipientEligibility.isEligibleRecipient(mob, victim,
                        RecipientEligibility.CareKind.ALLY_HEAL_SPELL, false);
    }

    private boolean isPursuingSelf(LivingEntity hostile) {
        return hostile instanceof Mob hm && hm.getTarget() == mob;
    }

    private boolean wasHurtByLivingRecently(ManagedCasterState state, long now, long windowTicks) {
        if (state.recentAttackerUuid(now, windowTicks) != null) {
            return true;
        }
        return mob.getLastHurtByMob() != null
                && (mob.tickCount - mob.getLastHurtByMobTimestamp()) <= windowTicks;
    }

    private static boolean hasOakskinEffect(Mob mob) {
        return BuiltInRegistries.MOB_EFFECT.getHolder(OAKSKIN_EFFECT_ID)
                .map(mob::hasEffect)
                .orElse(false);
    }

    boolean holdsRequiredItem(LoadoutEntry entry) {
        return CastRequestValidator.holdsRequiredItem(mob, entry);
    }

    private static long saturatingAdd(long a, long b) {
        long sum = a + b;
        return ((a ^ sum) & (b ^ sum)) < 0 ? Long.MAX_VALUE : sum;
    }

    int effectiveLevel(Resolved r) {
        int floor = CastRequest.boundLevel(r.spell(), r.entry().level());
        double perRank = MagicNpcsConfig.rankLevelPerRank();
        if (perRank <= 0.0) {
            return floor;
        }
        int rank = Math.max(0, adapter().level(mob));
        if (rank == 0) {
            return floor;
        }
        int ceiling = Math.min(r.spell().getMaxLevel(), floor + MagicNpcsConfig.rankLevelMaxBonus());
        long ranked = floor + (long) (rank * perRank);
        return (int) Math.max(floor, Math.min(ranked, ceiling));
    }

    int effectiveLevel(LoadoutEntry entry) {
        for (Resolved r : spells) {
            if (r.entry() == entry) {
                return effectiveLevel(r);
            }
        }
        return entry.level();
    }

    private double resolveCastChance(LoadoutEntry e) {
        return e.castChance() != null ? e.castChance() : MagicNpcsConfig.CAST_CHANCE.get();
    }

    private int resolveWindup(Resolved r) {
        Integer w = r.entry().windupTicks();
        return w != null ? w : MagicNpcsConfig.CAST_WINDUP_TICKS.get();
    }

    private int resolveCastTime(Resolved r) {
        return SpellCompat.effectiveCastTime(r.spell(), effectiveLevel(r), mob,
                r.entry().castTimeTicks(), r.entry().castTimeMultiplier());
    }

    private int resolveCooldown(Resolved r) {
        LoadoutPhase phase = activePhase();
        Double phaseMult = phase == null ? null : phase.cooldownMultiplier();
        return CooldownResolver.resolve(
                r.entry().cooldownTicks(),
                r.entry().cooldownMultiplier(),
                MagicNpcsConfig.COOLDOWN_MULTIPLIER.get(),
                phaseMult,
                r.spell().getSpellCooldown(),
                MagicNpcsConfig.MIN_COOLDOWN_TICKS.get());
    }

    private static int resolveCooldown(LoadoutEntry e, AbstractSpell spell, Double phaseMult) {
        return CooldownResolver.resolve(
                e == null ? null : e.cooldownTicks(),
                e == null ? null : e.cooldownMultiplier(),
                MagicNpcsConfig.COOLDOWN_MULTIPLIER.get(),
                phaseMult,
                spell.getSpellCooldown(),
                MagicNpcsConfig.MIN_COOLDOWN_TICKS.get());
    }

    static int cooldownFor(Mob mob, ResourceLocation spellId, AbstractSpell spell) {
        ResourceLocation canonical = spell != null && spell.getSpellResource() != null
                ? spell.getSpellResource()
                : IronsBridge.canonicalId(spellId);
        NpcSpellAttackGoal goal = CasterReconciler.findSpellGoal(mob);
        Double phaseMult = null;
        if (goal != null) {
            LoadoutPhase phase = goal.activePhase();
            phaseMult = phase == null ? null : phase.cooldownMultiplier();
            for (Resolved r : goal.spells) {
                if (r.canonicalId().equals(canonical)) {
                    return resolveCooldown(r.entry(), r.spell(), phaseMult);
                }
            }
        }
        return resolveCooldown(null, spell, phaseMult);
    }

    /** Find the installed {@link LoadoutEntry} for {@code canonicalId}, used by {@link CastRequestValidator}. */
    LoadoutEntry findInstalledEntry(ResourceLocation canonicalId) {
        if (canonicalId == null) {
            return null;
        }
        for (Resolved r : spells) {
            if (r.canonicalId().equals(canonicalId)) {
                return r.entry();
            }
        }
        return null;
    }

    private void scheduleNextDecision(int ticks) {
        ManagedCasterState state = state();
        int at = mob.tickCount + Math.max(1, ticks);
        if (at > state.nextDecisionTick()) {
            state.scheduleDecision(at, ticks >= idleInterval() && idleInterval() > combatInterval());
        }
    }

    private int combatInterval() {
        return MagicNpcsConfig.DECISION_INTERVAL_TICKS.get();
    }

    private int idleInterval() {
        return MagicNpcsConfig.SUPPORT_OUT_OF_COMBAT_INTERVAL_TICKS.get();
    }

    NpcAdapter adapter() {
        if (adapter == null || mob.tickCount - adapterResolvedAt >= ADAPTER_REFRESH_TICKS) {
            adapter = NpcAdapters.resolve(mob);
            adapterResolvedAt = mob.tickCount;
        }
        return adapter;
    }

    // --- Diagnostics seam (/magicnpcs why) -------------------------------------------------------

    boolean telegraphApplied() {
        return glowApplied;
    }

    public SpellcasterLoadout loadout() {
        return loadout;
    }

    public Mob mob() {
        return mob;
    }

    List<LoadoutEntry> castableEntries() {
        List<LoadoutEntry> out = new ArrayList<>(spells.size());
        for (Resolved r : spells) {
            out.add(r.entry());
        }
        return out;
    }

    int cooldownRemaining(ResourceLocation spell) {
        long remaining = state().cooldownRemaining(IronsBridge.canonicalId(spell), mob);
        return (int) Math.min(Integer.MAX_VALUE, remaining);
    }

    int ticksUntilNextDecision() {
        return Math.max(0, state().nextDecisionTick() - mob.tickCount);
    }

    MobCastSession session() {
        return session;
    }

    int plannedCooldown(LoadoutEntry entry) {
        for (Resolved r : spells) {
            if (r.entry() == entry) {
                return resolveCooldown(r);
            }
        }
        return 0;
    }

    LineOfFire.Geometry geometryOf(LoadoutEntry entry) {
        for (Resolved r : spells) {
            if (r.entry() == entry) {
                return SpellCompat.geometryOf(r.spell());
            }
        }
        return LineOfFire.Geometry.CORRIDOR;
    }

    int plannedWindup(LoadoutEntry entry) {
        for (Resolved r : spells) {
            if (r.entry() == entry) {
                return resolveWindup(r);
            }
        }
        return 0;
    }

    int plannedCastTime(LoadoutEntry entry) {
        for (Resolved r : spells) {
            if (r.entry() == entry) {
                return resolveCastTime(r);
            }
        }
        return 0;
    }

    int ironsEffectiveCastTime(LoadoutEntry entry) {
        for (Resolved r : spells) {
            if (r.entry() == entry) {
                return SpellCompat.effectiveCastTime(r.spell(), effectiveLevel(r), mob);
            }
        }
        return 0;
    }

    boolean hasCastDuration(LoadoutEntry entry) {
        for (Resolved r : spells) {
            if (r.entry() == entry) {
                return SpellCompat.hasCastDuration(r.spell());
            }
        }
        return false;
    }

    int manaCost(LoadoutEntry entry) {
        for (Resolved r : spells) {
            if (r.entry() == entry) {
                return r.spell().getManaCost(effectiveLevel(r));
            }
        }
        return 0;
    }

    private record Resolved(LoadoutEntry entry, AbstractSpell spell, ResourceLocation canonicalId, CastIntent intent) {}

    private record ActiveLesson(LessonDefinition def, Resolved resolved, double minRange, double maxRange,
                                double safety, int windup) {}

    private record Selection(Resolved resolved, CastIntent intent, LivingEntity recipient,
                             LivingEntity hostileContext, LessonDefinition lesson, int windup,
                             double safetyRadius, double maxRange, long lessonCooldown) {}
}
