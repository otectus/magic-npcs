package com.otectus.magicnpcs.integration.irons;

import com.otectus.magicnpcs.MagicNpcs;
import com.otectus.magicnpcs.api.event.MagicNpcCastEvent;
import com.otectus.magicnpcs.config.MagicNpcsConfig;
import com.otectus.magicnpcs.core.caster.CastIntent;
import com.otectus.magicnpcs.core.caster.RecipientPolicy;
import com.otectus.magicnpcs.core.loadout.LoadoutEntry;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Runs cast sessions that no goal owns (Easy NPC actions, CustomNPCs scripts), unified through
 * {@link CastCoordinator} so validation, lease reservation, focus/range/clearance checks, and
 * cooldown-before-Started ordering match the AI path identically (R04, R05, A07, A08).
 */
public final class DetachedCastDriver {

    private record Detached(Mob caster, MobCastSession session) {}

    private static final List<Detached> ACTIVE = new ArrayList<>();
    private static final List<Detached> PENDING_ADDITIONS = new ArrayList<>();
    private static final List<MobCastSession> PENDING_REMOVALS = new ArrayList<>();

    private static boolean processing;
    private static boolean tearingDown;

    private static final MagicNpcCastEvent.CastSource SOURCE = MagicNpcCastEvent.CastSource.SCRIPT;

    private DetachedCastDriver() {}

    public enum Refusal {
        SPELL_UNKNOWN,
        NOT_A_CASTER,
        ON_COOLDOWN,
        REFUSED,
        SHUTTING_DOWN
    }

    public record Result(boolean started, Refusal refusal, String detail) {
        static Result ok() {
            return new Result(true, null, null);
        }

        static Result no(Refusal refusal, String detail) {
            return new Result(false, refusal, detail);
        }
    }

    /**
     * Begin a detached one-off cast of {@code spellId} by {@code caster} via {@link CastCoordinator}.
     *
     * <p>Null target means a supported self action; non-null target requests offense unless the spell's
     * explicit beneficial binding positively approves that ally recipient (§7 R04).
     */
    public static Result cast(Mob caster, LivingEntity target, ResourceLocation spellId, int level) {
        if (caster == null || caster.level().isClientSide()) {
            return Result.no(Refusal.NOT_A_CASTER, "no server-side caster");
        }
        if (tearingDown) {
            return Result.no(Refusal.SHUTTING_DOWN, "the server is shutting down");
        }
        if (spellId == null) {
            return Result.no(Refusal.SPELL_UNKNOWN, "unknown spell null");
        }
        var spell = IronsBridge.getSpell(spellId);
        if (spell == null) {
            return Result.no(Refusal.SPELL_UNKNOWN, "unknown spell " + spellId
                    + " — run /magicnpcs spells to list the ids this build accepts");
        }
        ResourceLocation canonical = spell.getSpellResource() == null ? spellId : spell.getSpellResource();

        // Inherit mandatory rules from an installed entry when present (§7 R04).
        NpcSpellAttackGoal goal = CasterReconciler.findSpellGoal(caster);
        LoadoutEntry installed = goal == null ? null : goal.findInstalledEntry(canonical);

        RecipientPolicy.Rule rule = RecipientPolicy.ruleFor(canonical);
        CastIntent intent;
        if (target == null) {
            intent = rule.defaultSupportIntent() == CastIntent.SELF_AREA
                    ? CastIntent.SELF_AREA : CastIntent.SELF;
        } else if (rule.classification() == RecipientPolicy.Classification.ALLY_ENTITY
                || rule.classification() == RecipientPolicy.Classification.ALLY_AREA_FIELD) {
            intent = CastIntent.ALLY;
        } else if (installed != null && installed.role() == LoadoutEntry.Role.SUPPORT
                && installed.recipient() == CastIntent.ALLY) {
            intent = CastIntent.ALLY;
        } else {
            intent = CastIntent.ATTACK;
        }

        double clearance = installed != null
                ? installed.safetyRadius() : CastRequest.DEFAULT_DETACHED_CLEARANCE;
        CastRequest request = CastRequest.ofIntent(
                caster, intent, intent == CastIntent.SELF || intent == CastIntent.SELF_AREA ? null : target,
                null, spell, spellId, level, SOURCE, installed, clearance, -1L, null);

        // Detached SCRIPT casts always use Iron's native cast time, never the AI loadout's cast-time
        // override (ADR-0011), while still inheriting mandatory safety/item/range rules from installed.
        int castTime = SpellCompat.effectiveCastTime(spell, request.level(), caster);
        long cooldown = NpcSpellAttackGoal.cooldownFor(caster, canonical, spell);

        CastCoordinator.Outcome outcome = CastCoordinator.accept(request, null, castTime, cooldown, 0L);
        if (!outcome.accepted()) {
            Refusal refusal = outcome.problem() == CastRequestValidator.Problem.ON_COOLDOWN
                    ? Refusal.ON_COOLDOWN : Refusal.REFUSED;
            return Result.no(refusal, outcome.detail());
        }

        enqueue(new Detached(caster, outcome.session()));
        if (MagicNpcsConfig.debugLogging()) {
            MagicNpcs.LOGGER.info("[cast] detached cast of {} [{}] started ({} active)",
                    request.describe(), intent, activeCount());
        }
        return Result.ok();
    }

    private static void enqueue(Detached detached) {
        if (processing) {
            PENDING_ADDITIONS.add(detached);
        } else {
            ACTIVE.add(detached);
        }
    }

    public static void tickAll() {
        if (processing || (ACTIVE.isEmpty() && PENDING_ADDITIONS.isEmpty())) {
            return;
        }
        processing = true;
        try {
            drainPending();
            for (Iterator<Detached> it = ACTIVE.iterator(); it.hasNext(); ) {
                Detached detached = it.next();
                MobCastSession session = detached.session();
                Mob caster = detached.caster();
                if (caster == null || !caster.isAlive() || caster.isRemoved()) {
                    session.cancel(MobCastSession.CancelReason.CASTER_UNAVAILABLE);
                    it.remove();
                    continue;
                }
                com.otectus.magicnpcs.core.caster.ManagedCasterState st =
                        com.otectus.magicnpcs.core.caster.ManagedCasterState.peek(caster);
                if (st != null) {
                    st.invalidateLineOfFireCache();
                }
                if (session.spellWantsToStop()) {
                    session.cancel(MobCastSession.CancelReason.SPELL_ASKED_TO_STOP);
                    it.remove();
                    continue;
                }
                // Live safety subset (dimension, framework, focus, range, LOS, clearance, recipient)
                // is revalidated inside session.tick() before every native tick and pulse (§7 R04).
                if (!session.tick()) {
                    it.remove();
                }
            }
        } finally {
            processing = false;
        }
        drainPending();
    }

    /** Cancel any live detached session(s) owned by {@code mob} on unload or death. */
    public static void cancelFor(Mob mob, MobCastSession.CancelReason reason) {
        if (mob == null) {
            return;
        }
        MobCastSession.CancelReason effectiveReason =
                reason == null ? MobCastSession.CancelReason.CASTER_UNAVAILABLE : reason;
        PENDING_ADDITIONS.removeIf(d -> {
            if (d.caster() == mob || (d.caster() != null && d.caster().getUUID().equals(mob.getUUID()))) {
                d.session().cancel(effectiveReason);
                return true;
            }
            return false;
        });
        if (processing) {
            for (Detached d : List.copyOf(ACTIVE)) {
                if (d.caster() == mob || (d.caster() != null && d.caster().getUUID().equals(mob.getUUID()))) {
                    d.session().cancel(effectiveReason);
                    PENDING_REMOVALS.add(d.session());
                }
            }
        } else {
            for (Iterator<Detached> it = ACTIVE.iterator(); it.hasNext(); ) {
                Detached d = it.next();
                if (d.caster() == mob || (d.caster() != null && d.caster().getUUID().equals(mob.getUUID()))) {
                    d.session().cancel(effectiveReason);
                    it.remove();
                }
            }
        }
    }

    private static void drainPending() {
        if (!PENDING_REMOVALS.isEmpty()) {
            List<MobCastSession> removals = List.copyOf(PENDING_REMOVALS);
            PENDING_REMOVALS.clear();
            ACTIVE.removeIf(detached -> removals.contains(detached.session()));
        }
        if (!PENDING_ADDITIONS.isEmpty()) {
            List<Detached> additions = List.copyOf(PENDING_ADDITIONS);
            PENDING_ADDITIONS.clear();
            ACTIVE.addAll(additions);
        }
    }

    public static void clearAll() {
        tearingDown = true;
        boolean reentrant = processing;
        List<Detached> live = List.copyOf(ACTIVE);
        processing = true;
        try {
            for (Detached detached : live) {
                detached.session().cancel(MobCastSession.CancelReason.GOAL_STOPPED);
            }
        } finally {
            processing = reentrant;
        }
        if (reentrant) {
            live.forEach(detached -> PENDING_REMOVALS.add(detached.session()));
            PENDING_ADDITIONS.clear();
            return;
        }
        ACTIVE.clear();
        PENDING_ADDITIONS.clear();
        PENDING_REMOVALS.clear();
    }

    public static void armForNewServer() {
        tearingDown = false;
        processing = false;
        ACTIVE.clear();
        PENDING_ADDITIONS.clear();
        PENDING_REMOVALS.clear();
    }

    public static boolean isTearingDown() {
        return tearingDown;
    }

    public static int activeCount() {
        return ACTIVE.size() + PENDING_ADDITIONS.size();
    }
}
