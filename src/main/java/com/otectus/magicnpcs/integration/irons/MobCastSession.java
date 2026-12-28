package com.otectus.magicnpcs.integration.irons;

import com.otectus.magicnpcs.MagicNpcs;
import com.otectus.magicnpcs.api.event.MagicNpcCastEvent;
import com.otectus.magicnpcs.config.MagicNpcsConfig;
import com.otectus.magicnpcs.core.adapter.NpcAdapters;
import com.otectus.magicnpcs.core.caster.ActionLease;
import com.otectus.magicnpcs.core.caster.CastIntent;
import com.otectus.magicnpcs.core.caster.CasterFacing;
import com.otectus.magicnpcs.core.caster.MagicNpcEvents;
import com.otectus.magicnpcs.core.caster.ManagedCasterState;
import com.otectus.magicnpcs.core.caster.NpcActivityMarkers;
import com.otectus.magicnpcs.core.caster.RecipientPolicy;
import com.otectus.magicnpcs.core.diag.CastTelemetry;
import com.otectus.magicnpcs.core.runtime.ServerContext;
import com.otectus.magicnpcs.core.util.LineOfFire;
import io.redspace.ironsspellbooks.api.magic.MagicData;
import io.redspace.ironsspellbooks.api.spells.AbstractSpell;
import io.redspace.ironsspellbooks.api.spells.CastSource;
import io.redspace.ironsspellbooks.api.spells.CastType;
import io.redspace.ironsspellbooks.api.spells.ICastDataSerializable;
import io.redspace.ironsspellbooks.capabilities.magic.TargetEntityCastData;
import io.redspace.ironsspellbooks.spells.TargetAreaCastData;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.Vec3;

import java.util.UUID;

/**
 * One NPC spell cast driven through Iron's real casting lifecycle with strict cast-data ownership,
 * native target-binding verification, per-tick & pre-effect live safety revalidation, and at-most-once
 * terminal cleanup (R04, R05, A06, A07, A08).
 */
public final class MobCastSession {

    private static final String SLOT = "mainhand";
    private static final int CONTINUOUS_CADENCE = 10;
    /** Cadence for intermediate non-effect corridor checks during LONG/CONTINUOUS channels (release always checks). */
    private static final int CHANNEL_CORRIDOR_CHECK_INTERVAL = 4;

    private final Mob caster;
    private final AbstractSpell spell;
    private final int level;
    private final MagicData data;
    private final CastType castType;
    private final boolean ownsCastData;
    private final MagicNpcCastEvent.CastSource eventSource;
    private final CastIntent intent;
    private final CastRequest request;
    private final ActionLease.Token leaseToken;
    private final long attemptSequence;
    private final UUID boundRecipientUuid;
    private final float recipientHealthBefore;

    private LivingEntity target;
    private State state = State.CHANNELLING;
    private int lastTickedAt = Integer.MIN_VALUE;
    private int lastCorridorCheckedAt = Integer.MIN_VALUE;
    private boolean effectCommitted;
    private boolean effectEntered;
    private boolean cleanedUp;
    private boolean sessionOpened;
    private boolean finishHookFailed;
    private Runnable onTerminalCallback;

    public enum State { CHANNELLING, COMPLETE, CANCELLED }

    public enum CancelReason {
        TARGET_LOST("the target died, was removed, or became an ally"),
        TARGET_OUT_OF_RANGE("the target left the spell's range"),
        TARGET_NOT_VISIBLE("the target moved out of line of sight"),
        CASTER_UNAVAILABLE("the caster died, was removed, or had its AI disabled"),
        SPELL_ASKED_TO_STOP("Iron's asked the caster to stop this spell"),
        RECONCILED("the mob's loadout or configuration changed mid-cast"),
        GOAL_STOPPED("the casting goal was interrupted"),
        DIALOG_OPENED("a player started talking to this NPC"),
        ADAPTER_REFUSED("the NPC's own mod refused the cast at the moment it was committed"),
        SAFETY_REVOKED("live safety, focus, clearance, or recipient verification failed");

        private final String description;
        CancelReason(String description) { this.description = description; }
        public String description() { return description; }
    }

    public enum RefusalReason {
        BLACKLISTED("the spell is excluded by spells.spellBlacklist / spellWhitelist"),
        NOT_CASTABLE_BY_MOB("no verified mob-cast strategy"),
        NEEDS_TARGET("the spell needs a target entity and none was supplied"),
        INSUFFICIENT_MANA("the caster cannot afford the spell"),
        ALREADY_CASTING("the caster is already channelling a spell or holds foreign cast data"),
        PRE_CAST_REFUSED("Iron's pre-cast conditions or native target verification failed");

        private final String description;
        RefusalReason(String description) { this.description = description; }
        public String description() { return description; }
    }

    public record Start(MobCastSession session, RefusalReason refusal, String detail) {
        public boolean started() { return session != null; }
    }

    private MobCastSession(Mob caster, LivingEntity target, AbstractSpell spell, int level,
                           MagicData data, boolean ownsCastData,
                           MagicNpcCastEvent.CastSource eventSource, CastIntent intent,
                           CastRequest request, ActionLease.Token leaseToken, long attemptSequence) {
        this.caster = caster;
        this.target = target;
        this.spell = spell;
        this.level = level;
        this.data = data;
        this.castType = spell.getCastType();
        this.ownsCastData = ownsCastData;
        this.eventSource = eventSource;
        this.intent = intent == null ? (target == null ? CastIntent.SELF : CastIntent.ATTACK) : intent;
        this.request = request;
        this.leaseToken = leaseToken;
        this.attemptSequence = attemptSequence;
        this.boundRecipientUuid = target == null ? null : target.getUUID();
        this.recipientHealthBefore = target == null ? 0.0F : target.getHealth();
    }

    // --- Back-compat begin overloads -------------------------------------------------------------

    public static Start begin(Mob caster, LivingEntity target, AbstractSpell spell, int level) {
        return begin(caster, target, spell, level, MagicNpcCastEvent.CastSource.AI);
    }

    public static Start begin(Mob caster, LivingEntity target, AbstractSpell spell, int level,
                              MagicNpcCastEvent.CastSource eventSource) {
        return begin(caster, target, spell, level,
                SpellCompat.effectiveCastTime(spell, level, caster), eventSource);
    }

    public static Start begin(Mob caster, LivingEntity target, AbstractSpell spell, int level,
                              int resolvedCastTime, MagicNpcCastEvent.CastSource eventSource) {
        CastRequest req = CastRequest.of(caster, target, spell, spell.getSpellResource(), level, eventSource);
        return begin(req, resolvedCastTime, null, 0L);
    }

    /**
     * Full intent-aware begin used by {@link CastCoordinator} (R04, R05, A06, A08).
     */
    static Start begin(CastRequest request, int resolvedCastTime,
                       ActionLease.Token leaseToken, long attemptSequence) {
        if (request == null) {
            return new Start(null, RefusalReason.PRE_CAST_REFUSED, "null request");
        }
        Mob caster = request.caster();
        LivingEntity recipient = request.recipient();
        AbstractSpell spell = request.spell();
        int level = request.level();
        CastIntent intent = request.intent();

        if (!IronsBridge.isAllowedSpell(spell)) {
            return refuse(RefusalReason.BLACKLISTED, spell, caster, null);
        }
        if (!SpellCompat.castableByMob(spell)) {
            return refuse(RefusalReason.NOT_CASTABLE_BY_MOB, spell, caster,
                    SpellCompat.unsupportedReason(spell));
        }
        boolean requiresTarget = SpellCompat.requiresTargetEntity(spell) || intent == CastIntent.ALLY;
        if (requiresTarget && recipient == null) {
            return refuse(RefusalReason.NEEDS_TARGET, spell, caster, null);
        }
        if (!IronsBridge.canAfford(caster, spell, level)) {
            return refuse(RefusalReason.INSUFFICIENT_MANA, spell, caster, null);
        }

        Prepared prepared = prepare(caster, recipient, intent, spell, level, request.clearanceRadius());
        if (!prepared.passed()) {
            return refuse(prepared.refusal(), spell, caster, prepared.detail());
        }
        MagicData data = prepared.data();

        MobCastSession session = new MobCastSession(caster, recipient, spell, level, data,
                prepared.ownsCastData(), request.source(), intent, request, leaseToken, attemptSequence);
        ManagedCasterState.of(caster).setChannelling(true);
        NpcActivityMarkers.setCasting(caster, true);
        NpcActivityMarkers.setBusy(caster, true);
        int castTime = Math.max(0, resolvedCastTime);
        try {
            data.initiateCast(spell, level, castTime, CastSource.MOB, SLOT);
            spell.onServerPreCast(caster.level(), level, caster, data);
        } catch (RuntimeException | LinkageError failure) {
            session.releaseWithoutCharging();
            diagnose(caster, spell, "pre-cast", failure);
            return refuse(RefusalReason.PRE_CAST_REFUSED, spell, caster, failure.toString());
        }
        if (session.castType == CastType.LONG || session.castType == CastType.CONTINUOUS) {
            session.lastTickedAt = caster.tickCount;
        }
        // Single transaction point: Iron's accepted the cast; deduct mana once & snapshot economy.
        session.sessionOpened = true;
        CastTelemetry.recordSessionOpen();
        int manaCost = SpellCompat.manaCost(spell, level);
        if (manaCost < Integer.MAX_VALUE) {
            data.addMana(-manaCost);
        }
        IronsBridge.snapshotEconomy(caster);
        if (MagicNpcsConfig.debugLogging()) {
            MagicNpcs.LOGGER.info("[cast] {} began {} [{}] (lvl {}, {} for {}t): mana now {}",
                    EntityType.getKey(caster.getType()), spell.getSpellName(), intent, level,
                    session.castType, castTime, data.getMana());
        }
        return new Start(session, null, null);
    }

    private static void diagnose(Mob caster, AbstractSpell spell, String stage, Throwable failure) {
        ServerContext ctx = ServerContext.current();
        CastTelemetry.recordSpellException(
                caster != null && caster.level() != null ? ManagedCasterState.gameTime(caster) : 0L,
                caster == null ? null : caster.getUUID(),
                caster == null ? null : String.valueOf(EntityType.getKey(caster.getType())),
                spell == null || spell.getSpellResource() == null ? null : spell.getSpellResource().toString(),
                stage,
                ctx == null ? 0 : ctx.leases().activeLeaseCount());
        if (caster != null && spell != null && spell.getSpellResource() != null) {
            ManagedCasterState.of(caster).recordSpellError(
                    spell.getSpellResource(), ManagedCasterState.gameTime(caster));
            CastTelemetry.recordSpellBackoff();
        }
        MagicNpcs.LOGGER.error("[cast] {} threw during {} for {} (Iron's {}). This cast is abandoned; "
                        + "other casters are unaffected.",
                spell.getSpellResource(), stage, EntityType.getKey(caster.getType()),
                MagicNpcs.IRONS_VERIFIED_RANGE, failure);
    }

    private void releaseWithoutCharging() {
        state = State.CANCELLED;
        cleanedUp = true;
        if (sessionOpened) {
            sessionOpened = false;
            CastTelemetry.recordSessionClose();
        }
        try {
            data.resetCastingState();
            if (ownsCastData && data.getAdditionalCastData() != null) {
                data.resetAdditionalCastData();
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Best-effort cleanup on failure path.
        }
        ManagedCasterState.of(caster).setChannelling(false);
        NpcActivityMarkers.setCasting(caster, false);
        ServerContext ctx = ServerContext.current();
        if (ctx == null || !ctx.leases().isBusy(caster.getUUID(), ctx.overworldGameTime())) {
            NpcActivityMarkers.setBusy(caster, false);
        }
    }

    record Prepared(MagicData data, boolean ownsCastData, boolean passed, RefusalReason refusal, String detail) {
        Prepared(MagicData data, boolean ownsCastData, boolean passed, RefusalReason refusal) {
            this(data, ownsCastData, passed, refusal, null);
        }
    }

    /** Back-compat 4-arg prepare used by SpellAuditRun and tests. */
    static Prepared prepare(Mob caster, LivingEntity target, AbstractSpell spell, int level) {
        CastIntent intent = target == null ? CastIntent.SELF : CastIntent.ATTACK;
        return prepare(caster, target, intent, spell, level);
    }

    /** Back-compat 5-arg prepare. */
    static Prepared prepare(Mob caster, LivingEntity recipient, CastIntent intent,
                            AbstractSpell spell, int level) {
        return prepare(caster, recipient, intent, spell, level, 2.5D);
    }

    /**
     * Prepare cast data, run native {@code checkPreCastConditions}, and verify the actual bound
     * native target identity and area impact point (A06, A08, R04, R05).
     */
    static Prepared prepare(Mob caster, LivingEntity recipient, CastIntent intent,
                            AbstractSpell spell, int level, double clearanceRadius) {
        boolean isSelfIntent = intent == CastIntent.SELF || intent == CastIntent.SELF_AREA;
        LivingEntity aimEntity = isSelfIntent ? null : recipient;
        boolean needsTarget = (!isSelfIntent) && (SpellCompat.requiresTargetEntity(spell)
                || intent == CastIntent.ALLY
                || (SpellCompat.suppliesTargetOpportunistically(spell) && aimEntity != null));

        MagicData data = MagicData.getPlayerMagicData(caster);
        // A08: check BOTH isCasting() AND orphaned foreign additional data; preserve foreign data!
        if (data.isCasting() || data.getAdditionalCastData() != null) {
            return new Prepared(data, false, false, RefusalReason.ALREADY_CASTING,
                    data.isCasting() ? "already casting" : "foreign additional cast data present");
        }
        if (!isSelfIntent && aimEntity != null) {
            CasterFacing.snap(caster, aimEntity);
        }

        boolean installedInitial = installCastData(data, spell, aimEntity, needsTarget);
        boolean passed;
        try {
            passed = spell.checkPreCastConditions(caster.level(), level, caster, data);
        } catch (RuntimeException | LinkageError failure) {
            diagnose(caster, spell, "checkPreCastConditions", failure);
            passed = false;
        }
        // Because we guaranteed additionalCastData was null on entry, any data installed during
        // prepare OR replaced by checkPreCastConditions belongs to this preparation (A08).
        boolean ownsData = installedInitial || data.getAdditionalCastData() != null;

        if (!passed) {
            if (ownsData && data.getAdditionalCastData() != null) {
                try { data.resetAdditionalCastData(); } catch (RuntimeException ignored) {}
            }
            return new Prepared(data, ownsData, false, RefusalReason.PRE_CAST_REFUSED, "native pre-cast returned false");
        }

        // A06 / R05: inspect the actual additional-data object after any raycast!
        String bindingError = verifyNativeTargetBinding(caster, aimEntity, intent, spell, data, clearanceRadius);
        if (bindingError != null) {
            if (ownsData && data.getAdditionalCastData() != null) {
                try { data.resetAdditionalCastData(); } catch (RuntimeException ignored) {}
            }
            return new Prepared(data, ownsData, false, RefusalReason.PRE_CAST_REFUSED, bindingError);
        }

        return new Prepared(data, ownsData, true, null, null);
    }

    /**
     * Verify Iron's post-pre-cast {@link TargetEntityCastData} and {@link TargetAreaCastData} match
     * the authorized recipient and clear protected allies/bystanders (§7 R04 & R05).
     */
    private static String verifyNativeTargetBinding(Mob caster, LivingEntity expectedRecipient,
                                                    CastIntent intent, AbstractSpell spell,
                                                    MagicData data, double clearanceRadius) {
        if (!(caster.level() instanceof ServerLevel sl)) {
            return null;
        }
        var additional = data.getAdditionalCastData();
        ResourceLocation canon = spell.getSpellResource();
        RecipientPolicy.Rule rule = RecipientPolicy.ruleFor(canon);

        if (intent == CastIntent.ALLY) {
            if (additional instanceof TargetEntityCastData ted) {
                LivingEntity actual = ted.getTarget(sl);
                if (actual == null || expectedRecipient == null || actual != expectedRecipient) {
                    return "native ally raycast bound wrong entity ("
                            + (actual == null ? "null" : actual.getName().getString()) + ")";
                }
            } else if (rule.classification() == RecipientPolicy.Classification.ALLY_ENTITY
                    || rule.classification() == RecipientPolicy.Classification.SELF_OR_EXPLICIT_ALLY) {
                // §7 R05: explicit ally Haste / Blessing of Life MUST NOT fall back to self!
                return "native pre-cast did not bind intended ally entity (refusing self-fallback)";
            }
        } else if (intent == CastIntent.SELF) {
            if (additional instanceof TargetEntityCastData ted) {
                LivingEntity actual = ted.getTarget(sl);
                if (actual != null && actual != caster) {
                    return "self-cast spell unexpectedly bound another entity ("
                            + actual.getName().getString() + ")";
                }
            }
        } else if (intent == CastIntent.ATTACK) {
            if (additional instanceof TargetEntityCastData ted) {
                LivingEntity actual = ted.getTarget(sl);
                if (actual != null && expectedRecipient != null && actual != expectedRecipient) {
                    return "offensive target raycast bound wrong entity (" + actual.getName().getString() + ")";
                }
            } else if (additional instanceof TargetAreaCastData tad) {
                Vec3 center = tad.getCenter();
                if (center != null && MagicNpcsConfig.FRIENDLY_FIRE_CHECK.get()) {
                    double safeRadius = Math.max(2.5D, clearanceRadius);
                    if (!LineOfFire.isPointClearOfProtected(
                            caster, expectedRecipient, center, safeRadius, NpcAdapters.resolve(caster))) {
                        return "offensive target-area raycast bound protected ally/bystander inside blast radius";
                    }
                }
            }
        }
        return null;
    }

    private static boolean installCastData(MagicData data, AbstractSpell spell, LivingEntity target,
                                           boolean needsTarget) {
        if (needsTarget && target != null) {
            data.setAdditionalCastData(new TargetEntityCastData(target));
            return true;
        }
        if (data.getAdditionalCastData() == null) {
            ICastDataSerializable empty = spell.getEmptyCastData();
            if (empty != null) {
                data.setAdditionalCastData(empty);
                return true;
            }
        }
        return false;
    }

    private static Start refuse(RefusalReason reason, AbstractSpell spell, Mob caster, String detail) {
        if (MagicNpcsConfig.debugLogging()) {
            MagicNpcs.LOGGER.info("[cast] skipping {} for {}: {}{}", spell.getSpellName(),
                    EntityType.getKey(caster.getType()), reason.description(),
                    detail == null ? "" : " — " + detail);
        }
        return new Start(null, reason, detail);
    }

    void setOnTerminalCallback(Runnable callback) {
        this.onTerminalCallback = callback;
    }

    /**
     * Advance the cast by one server tick, revalidating the live safety subset BEFORE every
     * {@code onServerCastTick} and BEFORE every {@code onCast} pulse (§7 R04 step 5 / A07).
     */
    public boolean tick() {
        if (state != State.CHANNELLING) {
            return false;
        }
        if (caster.tickCount == lastTickedAt) {
            return true;
        }
        lastTickedAt = caster.tickCount;

        // Renew active lease while advancing.
        ServerContext ctx = ServerContext.current();
        if (ctx != null && leaseToken != null) {
            ctx.leases().renew(leaseToken, ctx.overworldGameTime(), 40L);
        }

        // Live safety revalidation before onServerCastTick (R04 step 5).
        // Fast invariants (alive, adapter, focus, target UUID, range, LOS, native binding) run EVERY tick;
        // the heavier corridor AABB scan runs every 4 intermediate ticks and ALWAYS on release ticks.
        int remainingBefore = data.getCastDurationRemaining();
        boolean releaseTick = remainingBefore <= 1
                || (castType == CastType.CONTINUOUS && remainingBefore % CONTINUOUS_CADENCE == 0);
        boolean checkCorridor = releaseTick
                || lastCorridorCheckedAt == Integer.MIN_VALUE
                || (caster.tickCount - lastCorridorCheckedAt) >= CHANNEL_CORRIDOR_CHECK_INTERVAL;
        if (checkCorridor) {
            lastCorridorCheckedAt = caster.tickCount;
        }
        CancelReason preTickFail = revalidateLiveSafety(checkCorridor);
        if (preTickFail != null) {
            terminate(State.CANCELLED, preTickFail);
            return false;
        }

        try {
            data.handleCastDuration();
            if (data.isCasting()) {
                spell.onServerCastTick(caster.level(), level, caster, data);
            }
        } catch (RuntimeException | LinkageError failure) {
            diagnose(caster, spell, "onServerCastTick", failure);
            terminate(State.CANCELLED, CancelReason.SPELL_ASKED_TO_STOP);
            return false;
        }
        if (target != null && target.isAlive() && intent != CastIntent.SELF && intent != CastIntent.SELF_AREA) {
            caster.getLookControl().setLookAt(target, 30.0F, 30.0F);
        }
        if (data.getCastDurationRemaining() <= 0) {
            if (castType == CastType.LONG || castType == CastType.INSTANT) {
                if (!enterEffect()) {
                    return false;
                }
            }
            terminate(State.COMPLETE, null);
            return false;
        }
        if (castType == CastType.CONTINUOUS
                && (data.getCastDurationRemaining() + 1) % CONTINUOUS_CADENCE == 0) {
            if (!enterEffect()) {
                return false;
            }
        }
        return true;
    }

    /**
     * Live safety subset rechecked before every tick and every effect pulse (§7 R04 step 5):
     * never re-rolls chance or demands already-spent mana/cooldown; blocks newly forbidden relations,
     * focus loss, clearance blockers, dimension shifts, or target identity changes.
     */
    private CancelReason revalidateLiveSafety(boolean checkCorridor) {
        if (boundRecipientUuid != null) {
            if (target == null || !boundRecipientUuid.equals(target.getUUID())) {
                return CancelReason.TARGET_LOST; // never retarget a live channel to a new UUID!
            }
        }
        if (request != null) {
            CastRequestValidator.Verdict live =
                    CastRequestValidator.validate(request, leaseToken, true, checkCorridor);
            if (!live.ok()) {
                return switch (live.problem()) {
                    case CASTER_UNAVAILABLE -> CancelReason.CASTER_UNAVAILABLE;
                    case TARGET_INVALID, TARGET_PROTECTED -> CancelReason.TARGET_LOST;
                    case OUT_OF_RANGE -> CancelReason.TARGET_OUT_OF_RANGE;
                    case TARGET_NOT_VISIBLE -> CancelReason.TARGET_NOT_VISIBLE;
                    default -> CancelReason.SAFETY_REVOKED;
                };
            }
            String bindErr = verifyNativeTargetBinding(
                    caster, target, intent, spell, data, request.clearanceRadius());
            if (bindErr != null) {
                return CancelReason.SAFETY_REVOKED;
            }
        }
        return null;
    }

    /**
     * Call {@code spell.onCast}, revalidating live safety + snapping permitted aim immediately before
     * release, and recording {@code effectEntered} BEFORE invoking external code.
     */
    private boolean enterEffect() {
        lastCorridorCheckedAt = caster.tickCount;
        CancelReason preEffectFail = revalidateLiveSafety(true);
        if (preEffectFail != null) {
            terminate(State.CANCELLED, preEffectFail);
            return false;
        }
        if (target != null && target.isAlive() && (intent == CastIntent.ATTACK || intent == CastIntent.ALLY)) {
            CasterFacing.snap(caster, target);
        }
        effectEntered = true;
        try {
            spell.onCast(caster.level(), level, caster, CastSource.MOB, data);
            effectCommitted = true;
            if (CastTelemetry.isTraceEnabled()) {
                ServerContext ctx = ServerContext.current();
                CastTelemetry.recordChannelPulse(
                        ManagedCasterState.gameTime(caster),
                        caster.getUUID(),
                        String.valueOf(EntityType.getKey(caster.getType())),
                        String.valueOf(spell.getSpellResource()),
                        intent.name(),
                        target == null ? null : String.valueOf(EntityType.getKey(target.getType())),
                        eventSource.name(),
                        ctx == null ? 0 : ctx.leases().activeLeaseCount());
            } else {
                CastTelemetry.recordChannelPulse(0L, null, null, null, null, null, null, 0);
            }
            return true;
        } catch (RuntimeException | LinkageError failure) {
            diagnose(caster, spell, "onCast", failure);
            terminate(State.CANCELLED, CancelReason.SPELL_ASKED_TO_STOP);
            return false;
        }
    }

    private void terminate(State terminal, CancelReason reason) {
        if (state != State.CHANNELLING) {
            return;
        }
        state = terminal;
        finish(terminal == State.CANCELLED);
        LivingEntity eventTarget = (intent == CastIntent.SELF || intent == CastIntent.SELF_AREA) ? null : target;
        ServerContext ctx = ServerContext.current();
        int activeLeases = ctx == null ? 0 : ctx.leases().activeLeaseCount();
        if (terminal == State.COMPLETE) {
            if (!finishHookFailed && spell.getSpellResource() != null) {
                ManagedCasterState.of(caster).clearSpellError(spell.getSpellResource());
            }
            if (CastTelemetry.isTraceEnabled()) {
                CastTelemetry.recordComplete(ManagedCasterState.gameTime(caster), caster.getUUID(),
                        String.valueOf(EntityType.getKey(caster.getType())),
                        String.valueOf(spell.getSpellResource()), intent.name(),
                        eventTarget == null ? null : String.valueOf(EntityType.getKey(eventTarget.getType())),
                        eventSource.name(), activeLeases);
            } else {
                CastTelemetry.recordComplete(0L, null, null, null, null, null, null, 0);
            }
            MagicNpcEvents.postCompleted(caster, spell.getSpellResource(), level, eventTarget, eventSource);
            CastCoordinator.onSessionCompleted(this);
        } else {
            String reasonCode = reason == null ? CancelReason.GOAL_STOPPED.name() : reason.name();
            if (CastTelemetry.isTraceEnabled()) {
                CastTelemetry.recordCancel(ManagedCasterState.gameTime(caster), caster.getUUID(),
                        String.valueOf(EntityType.getKey(caster.getType())),
                        String.valueOf(spell.getSpellResource()), intent.name(),
                        eventTarget == null ? null : String.valueOf(EntityType.getKey(eventTarget.getType())),
                        eventSource.name(), reasonCode, activeLeases);
            } else {
                CastTelemetry.recordCancel(0L, null, null, null, null, null, null, reasonCode, 0);
            }
            MagicNpcEvents.postCancelled(caster, spell.getSpellResource(), level, eventTarget, eventSource,
                    reason == null ? CancelReason.GOAL_STOPPED.description() : reason.description());
            CastCoordinator.onSessionCancelled(this);
        }
        if (onTerminalCallback != null) {
            Runnable cb = onTerminalCallback;
            onTerminalCallback = null;
            try {
                cb.run();
            } catch (RuntimeException ignored) {
                // Keep termination resilient.
            }
        }
    }

    public void cancel(CancelReason reason) {
        if (state != State.CHANNELLING) {
            return;
        }
        if (MagicNpcsConfig.debugLogging()) {
            MagicNpcs.LOGGER.info("[cast] {} cancelled {}: {}", EntityType.getKey(caster.getType()),
                    spell.getSpellName(), reason.description());
        }
        terminate(State.CANCELLED, reason);
    }

    private void finish(boolean cancelled) {
        if (cleanedUp) {
            return;
        }
        cleanedUp = true;
        if (sessionOpened) {
            sessionOpened = false;
            CastTelemetry.recordSessionClose();
        }
        try {
            spell.onServerCastComplete(caster.level(), level, caster, data, cancelled);
        } catch (RuntimeException | LinkageError failure) {
            finishHookFailed = true;
            diagnose(caster, spell, "onServerCastComplete", failure);
        } finally {
            try {
                // Note: Iron's resetCastingState() resets additional cast data on 3.16.x; only call
                // resetAdditionalCastData if we owned it AND it is still present (avoid double-dispose!).
                data.resetCastingState();
                if (ownsCastData && data.getAdditionalCastData() != null) {
                    data.resetAdditionalCastData();
                }
            } catch (RuntimeException | LinkageError failure) {
                finishHookFailed = true;
                diagnose(caster, spell, "resetCastingState", failure);
            }
            ManagedCasterState.of(caster).setChannelling(false);
            NpcActivityMarkers.setCasting(caster, false);
            IronsBridge.snapshotEconomy(caster);
            ServerContext ctx = ServerContext.current();
            if (ctx != null && leaseToken != null) {
                ctx.leases().release(leaseToken);
            }
            if (ctx == null || !ctx.leases().isBusy(caster.getUUID(), ctx.overworldGameTime())) {
                NpcActivityMarkers.setBusy(caster, false);
            }
        }
    }

    public boolean spellWantsToStop() {
        if (target == null || intent == CastIntent.SELF || intent == CastIntent.SELF_AREA) {
            return false;
        }
        try {
            return spell.shouldAIStopCasting(level, caster, target);
        } catch (RuntimeException | LinkageError failure) {
            diagnose(caster, spell, "shouldAIStopCasting", failure);
            return true;
        }
    }

    /** Retarget only if the entity matches the originally bound recipient UUID (never retarget mid-channel!). */
    public void retarget(LivingEntity newTarget) {
        if (boundRecipientUuid == null) {
            return;
        }
        if (newTarget == null || boundRecipientUuid.equals(newTarget.getUUID())) {
            this.target = newTarget;
        }
    }

    public boolean effectEntered() { return effectEntered; }
    public State state() { return state; }
    public boolean isRunning() { return state == State.CHANNELLING; }
    public boolean effectCommitted() { return effectCommitted; }
    public AbstractSpell spell() { return spell; }
    public int level() { return level; }
    public Mob caster() { return caster; }
    public LivingEntity target() { return target; }
    public CastIntent intent() { return intent; }
    public MagicNpcCastEvent.CastSource eventSource() { return eventSource; }
    public CastRequest request() { return request; }
    public long attemptSequence() { return attemptSequence; }
    public float recipientHealthBefore() { return recipientHealthBefore; }
    public int remainingTicks() { return Math.max(0, data.getCastDurationRemaining()); }
}
