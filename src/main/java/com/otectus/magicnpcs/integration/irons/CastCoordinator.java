package com.otectus.magicnpcs.integration.irons;

import com.otectus.magicnpcs.api.event.MagicNpcCastEvent;
import com.otectus.magicnpcs.config.MagicNpcsConfig;
import com.otectus.magicnpcs.core.assignment.ActorPolicy;
import com.otectus.magicnpcs.core.caster.ActionLease;
import com.otectus.magicnpcs.core.caster.CastIntent;
import com.otectus.magicnpcs.core.caster.MagicNpcEvents;
import com.otectus.magicnpcs.core.caster.ManagedCasterState;
import com.otectus.magicnpcs.core.diag.CastTelemetry;
import com.otectus.magicnpcs.core.persistence.FieldRecords;
import com.otectus.magicnpcs.core.runtime.ServerContext;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Unified 6-phase casting coordinator shared by {@link NpcSpellAttackGoal}, {@link DetachedCastDriver},
 * Easy NPC actions, and CustomNPCs scripts (R04, R05, A06, A07, A08).
 *
 * <p>Enforces one identical acceptance order across all drivers:
 * {@code Decide → Reserve → PreEvent → Recheck → Prepare/Accept (initiateCast + onServerPreCast +
 * mana debit + canonical/lesson/guard deadlines + economy snapshot) → Started → Advance → Finish}.
 */
public final class CastCoordinator {

    /** Shared defender offensive recovery ticks (§8 R11). */
    public static final long MCA_DEFENDER_RECOVERY_TICKS = 100L;

    /** Listener interface for neutral Phase 4/5 observers (ObservationService, lesson demonstration, rescue mood). */
    public interface LifecycleObserver {
        default void onAccepted(Mob caster, ResourceLocation canonicalSpell, CastIntent intent,
                                LivingEntity recipient, MagicNpcCastEvent.CastSource source,
                                long attemptSequence) {}
        default void onCompleted(Mob caster, ResourceLocation canonicalSpell, CastIntent intent,
                                 LivingEntity recipient, MagicNpcCastEvent.CastSource source,
                                 long attemptSequence, String lessonActionKey, float recipientHealthBefore) {}
        default void onCancelled(Mob caster, ResourceLocation canonicalSpell, long attemptSequence) {}
    }

    private static final List<LifecycleObserver> OBSERVERS = new CopyOnWriteArrayList<>();

    private CastCoordinator() {}

    public static void registerObserver(LifecycleObserver observer) {
        if (observer != null) {
            OBSERVERS.add(observer);
        }
    }

    public static void clearObserversForTest() {
        OBSERVERS.clear();
    }

    public record Outcome(boolean accepted, MobCastSession session,
                          CastRequestValidator.Problem problem, String detail) {
        public static Outcome ok(MobCastSession session) {
            return new Outcome(true, session, CastRequestValidator.Problem.NONE, null);
        }
        public static Outcome refused(CastRequestValidator.Problem problem, String detail) {
            return new Outcome(false, null, problem, detail);
        }
    }

    /**
     * Execute Phases 1–4 (Decide → Reserve → Prepare → Accept) atomically for one {@link CastRequest}.
     *
     * @param heldLease        already-acquired AI wind-up lease (if any), reused and handed to the session
     * @param resolvedCastTime cast duration in ticks
     * @param spellCooldown    resolved spell cooldown ticks
     * @param lessonCooldown   optional extra lesson tactic cooldown ticks (0 if none)
     */
    public static Outcome accept(CastRequest request, ActionLease.Token heldLease,
                                 int resolvedCastTime, long spellCooldown, long lessonCooldown) {
        CastTelemetry.recordAttempt();
        if (request == null) {
            CastTelemetry.recordRefuse(0L, null, null, null, null, null, null, null,
                    CastRequestValidator.Problem.SPELL_UNKNOWN.name(), 0, 0);
            return Outcome.refused(CastRequestValidator.Problem.SPELL_UNKNOWN, "unknown spell");
        }
        Mob caster = request.caster();
        LivingEntity recipient = request.recipient();
        CastIntent intent = request.intent();
        ServerContext ctx = ServerContext.current();
        long now = caster != null && caster.level() != null ? ManagedCasterState.gameTime(caster) : 0L;
        int activeLeases = ctx == null ? 0 : ctx.leases().activeLeaseCount();

        // 1. Decide: full mandatory validation.
        CastRequestValidator.Verdict verdict = CastRequestValidator.validate(request, heldLease, false);
        if (!verdict.ok()) {
            recordRefuseTelemetry(now, request, verdict.problem(), activeLeases);
            return Outcome.refused(verdict.problem(), verdict.describe());
        }

        // 2. Reserve: acquire single per-actor lease (and recipient claim for ALLY) if not already held.
        ActionLease.Token lease = heldLease;
        boolean acquiredHere = false;
        if (lease == null && ctx != null) {
            ActionLease.OwnerKind ownerKind = request.source() == MagicNpcCastEvent.CastSource.AI
                    ? ActionLease.OwnerKind.AI_CAST : ActionLease.OwnerKind.DETACHED_CAST;
            ActionLease.EffectFamily family = com.otectus.magicnpcs.core.caster.RecipientPolicy
                    .effectFamilyFor(request.canonicalId(), intent);
            lease = ctx.leases().tryAcquire(caster.getUUID(), ownerKind, ctx.overworldGameTime(),
                    Math.max(40L, resolvedCastTime + 40L),
                    intent == CastIntent.ALLY && recipient != null ? recipient.getUUID() : null,
                    family);
            if (lease == null) {
                recordRefuseTelemetry(now, request, CastRequestValidator.Problem.CASTER_BUSY, activeLeases);
                return Outcome.refused(CastRequestValidator.Problem.CASTER_BUSY, "actor or recipient already reserved");
            }
            acquiredHere = true;
        }

        // 3. Emit cancelable Pre event once (null target for SELF/SELF_AREA, beneficial recipient for ALLY).
        LivingEntity eventTarget = (intent == CastIntent.SELF || intent == CastIntent.SELF_AREA) ? null : recipient;
        boolean allowedByListeners;
        try {
            allowedByListeners = MagicNpcEvents.postCastPre(
                    caster, request.canonicalId(), request.level(), eventTarget, request.source());
        } catch (RuntimeException | LinkageError ex) {
            if (acquiredHere && ctx != null) {
                ctx.leases().release(lease);
            }
            throw ex;
        }
        if (!allowedByListeners) {
            if (acquiredHere && ctx != null) {
                ctx.leases().release(lease);
            }
            recordRefuseTelemetry(now, request, CastRequestValidator.Problem.ACTIVITY_REFUSED,
                    ctx == null ? 0 : ctx.leases().activeLeaseCount());
            return Outcome.refused(CastRequestValidator.Problem.ACTIVITY_REFUSED, "the cast was vetoed before it started");
        }

        // Invalidate same-tick LineOfFire cache so any world/entity mutation by Pre listeners forces a fresh scan,
        // then re-check mandatory validity AFTER listeners before calling Iron's (§7 R04 step 2).
        ManagedCasterState preState = ManagedCasterState.peek(caster);
        if (preState != null) {
            preState.invalidateLineOfFireCache();
        }
        CastRequestValidator.Verdict postVeto = CastRequestValidator.validate(request, lease, false);
        if (!postVeto.ok()) {
            if (acquiredHere && ctx != null) {
                ctx.leases().release(lease);
            }
            recordRefuseTelemetry(now, request, postVeto.problem(),
                    ctx == null ? 0 : ctx.leases().activeLeaseCount());
            return Outcome.refused(postVeto.problem(), postVeto.describe());
        }

        // Allocate unique attempt sequence in durable economy if available.
        long attemptSeq = nextAttemptSequence(caster);
        float manaBefore = IronsBridge.currentMana(caster);

        // 4. Prepare & Accept: initiateCast -> onServerPreCast -> deduct mana once.
        MobCastSession.Start start = MobCastSession.begin(request, resolvedCastTime, lease, attemptSeq);
        if (!start.started()) {
            if (acquiredHere && ctx != null) {
                ctx.leases().release(lease);
            }
            String detail = start.refusal() == null
                    ? String.valueOf(start.detail())
                    : start.refusal().description() + (start.detail() == null ? "" : " (" + start.detail() + ")");
            MagicNpcEvents.postFailed(caster, request.canonicalId(), request.level(), eventTarget,
                    request.source(), detail);
            recordRefuseTelemetry(now, request, CastRequestValidator.Problem.ACTIVITY_REFUSED,
                    ctx == null ? 0 : ctx.leases().activeLeaseCount());
            return Outcome.refused(CastRequestValidator.Problem.ACTIVITY_REFUSED, detail);
        }

        // 5. Commit deadlines BEFORE publishing Started (A08: unified order for AI and detached!).
        long effectiveCooldown = Math.max(spellCooldown, lessonCooldown);
        ManagedCasterState state = ManagedCasterState.of(caster);
        state.startDurableCooldown(caster, request.canonicalId(), effectiveCooldown);
        int sharedRecovery = resolveSharedRecoveryTicks(caster);
        if (sharedRecovery > 0) {
            state.startSharedRecovery(caster, sharedRecovery);
        }
        recordExtraDeadlines(caster, request, lessonCooldown);

        float manaAfter = IronsBridge.currentMana(caster);
        if (CastTelemetry.isTraceEnabled()) {
            int windup = request.entry() != null && request.entry().windupTicks() != null
                    ? request.entry().windupTicks() : MagicNpcsConfig.CAST_WINDUP_TICKS.get();
            CastTelemetry.recordAccept(
                    now,
                    caster.getUUID(),
                    String.valueOf(EntityType.getKey(caster.getType())),
                    String.valueOf(request.canonicalId()),
                    state.loadoutSource() == null ? null : state.loadoutSource().toString(),
                    intent.name(),
                    recipient == null ? null : String.valueOf(EntityType.getKey(recipient.getType())),
                    request.source().name(),
                    request.spell().getSpellCooldown(),
                    (int) Math.min(Integer.MAX_VALUE, effectiveCooldown),
                    FieldRecords.saturatingAdd(now, Math.max(0L, effectiveCooldown)),
                    MagicNpcsConfig.DECISION_INTERVAL_TICKS.get(),
                    windup,
                    resolvedCastTime,
                    manaAfter - manaBefore,
                    ctx == null ? 0 : ctx.leases().activeLeaseCount(),
                    state.catalogGeneration());
        } else {
            CastTelemetry.recordAccept(0L, null, null, null, null, null, null, null,
                    0, 0, 0L, 0, 0, 0, 0.0F, 0, 0);
        }

        // 6. Notify observers of acceptance, then publish Started!
        for (LifecycleObserver obs : OBSERVERS) {
            try {
                obs.onAccepted(caster, request.canonicalId(), intent, eventTarget, request.source(), attemptSeq);
            } catch (RuntimeException ignored) {}
        }
        MagicNpcEvents.postStarted(caster, request.canonicalId(), request.level(), eventTarget, request.source());

        return Outcome.ok(start.session());
    }

    private static void recordRefuseTelemetry(long now, CastRequest request,
                                              CastRequestValidator.Problem problem, int activeLeases) {
        if (!CastTelemetry.isTraceEnabled()) {
            CastTelemetry.recordRefuse(0L, null, null, null, null, null, null, null,
                    problem == null ? "UNKNOWN" : problem.name(), 0, 0);
            return;
        }
        Mob caster = request.caster();
        ManagedCasterState st = caster == null ? null : ManagedCasterState.peek(caster);
        CastTelemetry.recordRefuse(
                now,
                caster == null ? null : caster.getUUID(),
                caster == null ? null : String.valueOf(EntityType.getKey(caster.getType())),
                String.valueOf(request.canonicalId()),
                st == null || st.loadoutSource() == null ? null : st.loadoutSource().toString(),
                request.intent() == null ? null : request.intent().name(),
                request.recipient() == null ? null : String.valueOf(EntityType.getKey(request.recipient().getType())),
                request.source() == null ? null : request.source().name(),
                problem == null ? "UNKNOWN" : problem.name(),
                activeLeases,
                st == null ? 0 : st.catalogGeneration());
    }

    /** Resolve optional shared per-caster recovery floor: active phase > loadout > server config (0 = off). */
    static int resolveSharedRecoveryTicks(Mob caster) {
        NpcSpellAttackGoal goal = null;
        ManagedCasterState state = ManagedCasterState.peek(caster);
        if (state != null && state.owned().ownedCastGoal() instanceof NpcSpellAttackGoal ownedGoal) {
            goal = ownedGoal;
        } else {
            goal = CasterReconciler.findSpellGoal(caster);
        }
        if (goal != null) {
            var activePhase = goal.activePhase();
            if (activePhase != null && activePhase.globalCastCooldownTicks() != null) {
                return Math.max(0, activePhase.globalCastCooldownTicks());
            }
            Integer override = goal.loadout().globalCastCooldownTicks();
            if (override != null) {
                return Math.max(0, override);
            }
        }
        return MagicNpcsConfig.globalCastCooldownTicks();
    }

    private static long nextAttemptSequence(Mob caster) {
        if (caster.level() instanceof ServerLevel sl) {
            FieldRecords records = FieldRecords.get(sl);
            if (records != null && !records.isReadOnly()) {
                long seq = records.getOrCreateEconomy(caster.getUUID()).nextAcceptedSequence();
                records.markModified();
                return seq;
            }
        }
        return System.nanoTime();
    }

    private static void recordExtraDeadlines(Mob caster, CastRequest request, long lessonCooldown) {
        if (!(caster.level() instanceof ServerLevel sl)) {
            return;
        }
        FieldRecords records = FieldRecords.get(sl);
        if (records == null || records.isReadOnly()) {
            return;
        }
        long now = ManagedCasterState.gameTime(caster);
        FieldRecords.EconomyRecord econ = records.getOrCreateEconomy(caster.getUUID());
        boolean dirty = false;
        if (request.activeLessonActionKey() != null && lessonCooldown > 0L) {
            econ.startActionCooldown(request.activeLessonActionKey(), now, lessonCooldown);
            dirty = true;
        }
        if (request.intent() == CastIntent.ATTACK
                && ActorPolicy.classify(caster) == ActorPolicy.SubjectClass.MCA_RESIDENT) {
            econ.startGuardRecovery(now, MCA_DEFENDER_RECOVERY_TICKS);
            dirty = true;
        }
        if (dirty) {
            records.markModified();
        }
    }

    static void onSessionCompleted(MobCastSession session) {
        LivingEntity eventTarget = (session.intent() == CastIntent.SELF || session.intent() == CastIntent.SELF_AREA)
                ? null : session.target();
        String actionKey = session.request() == null ? null : session.request().activeLessonActionKey();
        for (LifecycleObserver obs : OBSERVERS) {
            try {
                obs.onCompleted(session.caster(), session.spell().getSpellResource(), session.intent(),
                        eventTarget, session.eventSource(), session.attemptSequence(),
                        actionKey, session.recipientHealthBefore());
            } catch (RuntimeException ignored) {}
        }
    }

    static void onSessionCancelled(MobCastSession session) {
        for (LifecycleObserver obs : OBSERVERS) {
            try {
                obs.onCancelled(session.caster(), session.spell().getSpellResource(), session.attemptSequence());
            } catch (RuntimeException ignored) {}
        }
    }
}
