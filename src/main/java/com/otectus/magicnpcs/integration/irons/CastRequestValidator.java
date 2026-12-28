package com.otectus.magicnpcs.integration.irons;

import com.otectus.magicnpcs.config.MagicNpcsConfig;
import com.otectus.magicnpcs.core.SchoolData;
import com.otectus.magicnpcs.core.adapter.NpcAdapter;
import com.otectus.magicnpcs.core.adapter.NpcAdapters;
import com.otectus.magicnpcs.core.assignment.ActorPolicy;
import com.otectus.magicnpcs.core.assignment.HostPolicyHooks;
import com.otectus.magicnpcs.core.caster.ActionLease;
import com.otectus.magicnpcs.core.caster.CastIntent;
import com.otectus.magicnpcs.core.caster.FrameworkEligibility;
import com.otectus.magicnpcs.core.caster.ManagedCasterState;
import com.otectus.magicnpcs.core.caster.RecipientPolicy;
import com.otectus.magicnpcs.core.loadout.LoadoutEntry;
import com.otectus.magicnpcs.core.persistence.FieldRecords;
import com.otectus.magicnpcs.core.runtime.ServerContext;
import com.otectus.magicnpcs.core.training.RecipientEligibility;
import com.otectus.magicnpcs.core.util.LineOfFire;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/**
 * Single side-effect-free mandatory validation policy shared across AI, detached scripts, Easy NPC
 * actions, and CustomNPCs (R04, R05, A06, A07).
 *
 * <p>Checks master switch, Peaceful difficulty, actor eligibility/framework/proxy/custody/surrender,
 * spell allow-list & capability, recipient policy, support-vs-attack adapter permission
 * ({@code canSupportCastNow} vs {@code canCastNow}), global focus & per-entry required held item,
 * recipient eligibility/range/LOS/corridor/area clearance, durable + in-memory canonical cooldowns,
 * and mana affordability. Writes zero NBT, creates zero state, spends nothing, consumes zero RNG.
 */
public final class CastRequestValidator {

    /** Detached author-only attack max range when no installed entry supplies one (§7 R04). */
    public static final double DETACHED_MAX_RANGE = 24.0D;

    private CastRequestValidator() {}

    /** Why a request is refused. Existing enum names are preserved for commands, scripts, and tests. */
    public enum Problem {
        NONE("the request is valid"),
        SPELL_UNKNOWN("no spell is registered under that id"),
        NOT_SERVER_SIDE("casting was requested on the client"),
        CASTER_UNAVAILABLE("the caster is dead, removed, sleeping, or has its AI disabled"),
        FRAMEWORK_UNSUPPORTED("the NPC's own mod is at a build this bridge does not support"),
        FRAMEWORK_UNAVAILABLE("the NPC's own mod is installed but its bridge is not running"),
        FRAMEWORK_DISABLED("the integration for the NPC's own mod is switched off"),
        SPELL_BLACKLISTED("the spell is excluded by spells.spellBlacklist / spellWhitelist"),
        NOT_CASTABLE_BY_MOB("no verified mob-cast strategy for this spell"),
        CASTER_BUSY("the caster is already channelling a spell or performing another action"),
        ACTIVITY_REFUSED("the NPC's own mod says it may not act right now"),
        NEEDS_TARGET("the spell needs a target entity and none was supplied"),
        TARGET_INVALID("the target is dead, removed, or not in the caster's level"),
        TARGET_IS_CASTER("the caster was given as its own offensive target"),
        TARGET_PROTECTED("the target is protected or not an eligible recipient"),
        TARGET_NOT_VISIBLE("the target is not in line of sight"),
        ON_COOLDOWN("the spell is still resting"),
        INSUFFICIENT_MANA("the caster cannot afford the spell"),
        MASTER_DISABLED("general.enableSpellcasting is false"),
        FOCUS_MISSING("a required spell focus or held item is missing"),
        OUT_OF_RANGE("the recipient is outside the spell's legal range"),
        LANE_BLOCKED("a protected bystander or conflicting occupant is in the way"),
        RECIPIENT_INCOMPATIBLE("the spell's recipient mode is not permitted for this cast"),
        COOLDOWN_SATURATED("the caster's live cooldown ledger is saturated");

        private final String description;

        Problem(String description) {
            this.description = description;
        }

        public String description() {
            return description;
        }
    }

    public record Verdict(Problem problem, String detail) {
        private static final Verdict OK = new Verdict(Problem.NONE, null);

        public boolean ok() {
            return problem == Problem.NONE;
        }

        public String describe() {
            return problem.description() + (detail == null ? "" : " — " + detail);
        }
    }

    public static Verdict ok() {
        return Verdict.OK;
    }

    private static Verdict no(Problem problem, String detail) {
        return new Verdict(problem, detail);
    }

    /** Full mandatory check for initial cast admission (Decide phase, §7 R04). */
    public static Verdict validate(CastRequest request) {
        return validate(request, null, false);
    }

    /**
     * Validate with an optional already-held {@link ActionLease.Token} (e.g. when advancing from
     * wind-up into acceptance on the same reservation) and {@code releaseSubsetOnly} for live
     * continuation/pulse revalidation (§7 R04 step 5: do NOT re-check spent mana or own cooldown!).
     */
    public static Verdict validate(CastRequest request, ActionLease.Token heldLease,
                                   boolean releaseSubsetOnly) {
        return validate(request, heldLease, releaseSubsetOnly, true);
    }

    /**
     * As {@link #validate(CastRequest, ActionLease.Token, boolean)}, with explicit control over
     * whether the corridor entity scan runs on intermediate non-release channel ticks (0.9.4 A3).
     * Initial admission and every {@code onCast} effect release always pass {@code checkCorridor = true}.
     */
    public static Verdict validate(CastRequest request, ActionLease.Token heldLease,
                                   boolean releaseSubsetOnly, boolean checkCorridor) {
        if (request == null) {
            return no(Problem.SPELL_UNKNOWN, "run /magicnpcs spells to list the ids this build accepts");
        }
        Mob caster = request.caster();
        if (caster == null || caster.level().isClientSide()) {
            return no(Problem.NOT_SERVER_SIDE, null);
        }
        if (!MagicNpcsConfig.spellcastingEnabled()) {
            return no(Problem.MASTER_DISABLED, null);
        }
        if (MagicNpcsConfig.PEACEFUL_DISABLES_CASTING.get()
                && caster.level().getDifficulty() == Difficulty.PEACEFUL) {
            return no(Problem.ACTIVITY_REFUSED, "difficulty is Peaceful");
        }
        if (!caster.isAlive() || caster.isRemoved() || caster.isDeadOrDying()
                || caster.isNoAi() || caster.isSleeping()) {
            return no(Problem.CASTER_UNAVAILABLE, null);
        }

        // Exact framework pin first (preserves MN-002 exact Problem codes).
        FrameworkEligibility.Verdict framework = FrameworkEligibility.check(caster);
        if (!framework.allowed()) {
            return switch (framework.decision()) {
                case UNSUPPORTED_FRAMEWORK -> no(Problem.FRAMEWORK_UNSUPPORTED, framework.detail());
                case FRAMEWORK_DISABLED -> no(Problem.FRAMEWORK_DISABLED, framework.detail());
                default -> no(Problem.FRAMEWORK_UNAVAILABLE, framework.detail());
            };
        }

        // Hard actor eligibility: disabledEntityTypes, compat.mca=false, proxies, custody, native IMagicEntity.
        ActorPolicy.EligibilityVerdict elig = ActorPolicy.checkEligibility(caster, true);
        if (!elig.allowed()) {
            return no(Problem.ACTIVITY_REFUSED, elig.detail());
        }

        // Surrender truce check (Mob Compatibility §9 R14: a truce holder cannot attack!).
        if (request.intent() == CastIntent.ATTACK
                && HostPolicyHooks.mobCompat().map(h -> h.isSurrendered(caster) || h.isCalmlySurrendered(caster)).orElse(false)) {
            return no(Problem.ACTIVITY_REFUSED, "caster is currently surrendered under a truce");
        }

        if (!IronsBridge.isAllowedSpell(request.spell())) {
            return no(Problem.SPELL_BLACKLISTED, request.describe());
        }
        if (!SpellCompat.castableByMob(request.spell())) {
            return no(Problem.NOT_CASTABLE_BY_MOB, SpellCompat.unsupportedReason(request.spell()));
        }

        // Reservation check (only when we don't already own the lease).
        if (!releaseSubsetOnly) {
            ServerContext ctx = ServerContext.current();
            if (ctx != null) {
                long now = ctx.overworldGameTime();
                if (heldLease == null && ctx.leases().isBusy(caster.getUUID(), now)) {
                    return no(Problem.CASTER_BUSY, null);
                }
            }
        }

        // Adapter activity check: support intents use canSupportCastNow, attacks use canCastNow (A07!).
        NpcAdapter adapter = NpcAdapters.resolve(caster);
        boolean supportIntent = request.intent().isSupport();
        if (supportIntent ? !adapter.canSupportCastNow(caster) : !adapter.canCastNow(caster)) {
            return no(Problem.ACTIVITY_REFUSED, null);
        }

        // Global spell focus & per-entry required held item on BOTH AI and detached paths (A07!).
        Verdict focus = validateFocusAndRequiredItem(caster, request);
        if (!focus.ok()) {
            return focus;
        }

        // Recipient, range, LOS, and corridor/area clearance (A06 / A07 / R05).
        Verdict recipient = validateRecipientAndSafety(caster, request, adapter, releaseSubsetOnly, checkCorridor);
        if (!recipient.ok()) {
            return recipient;
        }

        if (releaseSubsetOnly) {
            return ok();
        }

        // Canonical cooldown (both in-memory and durable FieldRecords) + shared recovery + error backoff + mana.
        long now = ManagedCasterState.gameTime(caster);
        ManagedCasterState state = ManagedCasterState.peek(caster);
        long rem = state != null ? state.cooldownRemaining(request.canonicalId(), now) : 0L;
        long sharedRem = state != null ? state.sharedRecoveryRemaining(now) : 0L;
        long errorBackoffRem = state != null ? state.spellErrorBackoffRemaining(request.canonicalId(), now) : 0L;
        if (caster.level() instanceof ServerLevel sl) {
            FieldRecords records = FieldRecords.get(sl);
            if (records != null) {
                FieldRecords.EconomyRecord econ = records.peekEconomy(caster.getUUID());
                if (econ != null) {
                    rem = Math.max(rem, econ.spellCooldownRemaining(request.canonicalId(), now));
                    sharedRem = Math.max(sharedRem, econ.sharedRecoveryRemaining(now));
                    if (request.activeLessonActionKey() != null) {
                        rem = Math.max(rem, econ.actionCooldownRemaining(request.activeLessonActionKey(), now));
                    }
                    if (request.intent() == CastIntent.ATTACK
                            && ActorPolicy.classify(caster) == ActorPolicy.SubjectClass.MCA_RESIDENT) {
                        rem = Math.max(rem, econ.guardRecoveryRemaining(now));
                    }
                    if (rem == 0L && econ.isSaturatedForNewSpell(request.canonicalId(), now)) {
                        return no(Problem.COOLDOWN_SATURATED, "256 live cooldown deadlines reached");
                    }
                }
            }
        }
        if (errorBackoffRem > 0L) {
            int strikes = state == null ? 1 : state.spellErrorCount(request.canonicalId());
            return no(Problem.ON_COOLDOWN, "isolated after " + strikes + " spell error(s): "
                    + errorBackoffRem + " ticks left");
        }
        if (rem > 0L) {
            return no(Problem.ON_COOLDOWN, rem + " ticks left");
        }
        if (sharedRem > 0L) {
            return no(Problem.ON_COOLDOWN, "shared recovery: " + sharedRem + " ticks left");
        }
        if (!IronsBridge.canAfford(caster, request.spell(), request.level())) {
            return no(Problem.INSUFFICIENT_MANA, null);
        }
        return ok();
    }

    /** Check global focus requirement AND per-entry required held item (A07 parity). */
    public static Verdict validateFocusAndRequiredItem(Mob caster, CastRequest request) {
        if (MagicNpcsConfig.REQUIRE_SPELL_FOCUS.get() && !IronsBridge.holdsSpellFocus(caster)) {
            boolean satisfiedBySchool = false;
            if (MagicNpcsConfig.SCHOOLS_SCHOOL_AWARE_FOCUS.get()) {
                ResourceLocation school = SchoolData.getSchool(caster);
                if (school != null && IronsBridge.holdsSchoolFocus(caster, school)) {
                    satisfiedBySchool = true;
                }
            }
            if (!satisfiedBySchool) {
                return no(Problem.FOCUS_MISSING, "equipment.requireSpellFocus requires #magicnpcs:spell_focuses");
            }
        }
        LoadoutEntry entry = request.entry();
        if (entry == null) {
            // Detached cast referencing an installed entry inherits its mandatory held-item rule (§7 R04).
            NpcSpellAttackGoal goal = CasterReconciler.findSpellGoal(caster);
            if (goal != null) {
                entry = goal.findInstalledEntry(request.canonicalId());
            }
        }
        if (entry != null && entry.requireHeldItem() && !holdsRequiredItem(caster, entry)) {
            return no(Problem.FOCUS_MISSING, "spell entry requires held item");
        }
        return ok();
    }

    public static boolean holdsRequiredItem(Mob mob, LoadoutEntry entry) {
        if (!entry.requireHeldItem()) {
            return true;
        }
        return switch (entry.requiredHand()) {
            case MAIN -> matchesRequirement(mob.getItemInHand(InteractionHand.MAIN_HAND), entry);
            case OFF -> matchesRequirement(mob.getItemInHand(InteractionHand.OFF_HAND), entry);
            case EITHER -> matchesRequirement(mob.getItemInHand(InteractionHand.MAIN_HAND), entry)
                    || matchesRequirement(mob.getItemInHand(InteractionHand.OFF_HAND), entry);
        };
    }

    private static boolean matchesRequirement(ItemStack stack, LoadoutEntry entry) {
        if (stack.isEmpty()) {
            return false;
        }
        if (entry.requiredItems().isEmpty()) {
            return stack.is(IronsBridge.SPELL_FOCUSES);
        }
        for (String ref : entry.requiredItems()) {
            if (ref.startsWith("#")) {
                ResourceLocation tagId = ResourceLocation.tryParse(ref.substring(1));
                if (tagId != null && stack.is(TagKey.create(Registries.ITEM, tagId))) {
                    return true;
                }
            } else {
                ResourceLocation itemId = ResourceLocation.tryParse(ref);
                Item item = itemId == null ? null : BuiltInRegistries.ITEM.getOptional(itemId).orElse(null);
                if (item != null && stack.is(item)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Verdict validateRecipientAndSafety(Mob caster, CastRequest request,
                                                      NpcAdapter adapter, boolean releaseSubsetOnly,
                                                      boolean checkCorridor) {
        CastIntent intent = request.intent();
        LivingEntity target = request.recipient();
        RecipientPolicy.Rule policyRule = RecipientPolicy.ruleFor(request.canonicalId());

        return switch (intent) {
            case SELF -> {
                // Reject targetless offensive spells or ally-only spells invoked as SELF (R04/R05).
                if (policyRule.classification() == RecipientPolicy.Classification.ALLY_ENTITY
                        || policyRule.classification() == RecipientPolicy.Classification.ALLY_AREA_FIELD) {
                    yield no(Problem.RECIPIENT_INCOMPATIBLE, request.canonicalId() + " requires an eligible ally");
                }
                if (SpellCompat.requiresTargetEntity(request.spell())
                        && policyRule.classification() == RecipientPolicy.Classification.UNREVIEWED) {
                    yield no(Problem.NEEDS_TARGET, request.describe());
                }
                yield ok();
            }
            case SELF_AREA -> {
                double areaRadius = policyRule.conservativeAreaRadius() > 0.0D
                        ? policyRule.conservativeAreaRadius() : Math.max(4.0D, request.clearanceRadius());
                if (!LineOfFire.isAreaClearForSupport(caster, caster, areaRadius, adapter)) {
                    yield no(Problem.LANE_BLOCKED, "conflicting occupant inside self-area radius " + areaRadius);
                }
                yield ok();
            }
            case ALLY -> {
                if (target == null) {
                    yield no(Problem.NEEDS_TARGET, "ally support spell requires an eligible ally recipient");
                }
                if (target == caster) {
                    yield no(Problem.RECIPIENT_INCOMPATIBLE, "ally-only cast cannot target self");
                }
                if (!target.isAlive() || target.isRemoved() || target.level() != caster.level()) {
                    yield no(Problem.TARGET_INVALID, null);
                }
                RecipientEligibility.CareKind careKind =
                        policyRule.classification() == RecipientPolicy.Classification.SELF_OR_EXPLICIT_ALLY
                                ? RecipientEligibility.CareKind.ALLY_BUFF_SPELL
                                : RecipientEligibility.CareKind.ALLY_HEAL_SPELL;
                if (!RecipientEligibility.isEligibleRecipient(caster, target, careKind, false)) {
                    yield no(Problem.TARGET_PROTECTED, "recipient does not satisfy positive ally eligibility");
                }
                // Check range bounds on ally spells
                LoadoutEntry entry = request.entry();
                if (entry != null) {
                    double d2 = caster.distanceToSqr(target);
                    double maxR = entry.effectiveAllyRadius();
                    if (d2 > maxR * maxR || (!releaseSubsetOnly && d2 < entry.minRange() * entry.minRange())) {
                        yield no(Problem.OUT_OF_RANGE, "ally outside legal range");
                    }
                }
                if (!caster.getSensing().hasLineOfSight(target)) {
                    yield no(Problem.TARGET_NOT_VISIBLE, null);
                }
                if (policyRule.classification() == RecipientPolicy.Classification.ALLY_AREA_FIELD) {
                    double fieldRadius = policyRule.conservativeAreaRadius() > 0.0D
                            ? policyRule.conservativeAreaRadius() : 4.0D;
                    if (!LineOfFire.isAreaClearForSupport(caster, target, fieldRadius, adapter)) {
                        yield no(Problem.LANE_BLOCKED, "ally healing field has conflicting occupants");
                    }
                }
                yield ok();
            }
            case ATTACK -> {
                if (target == null) {
                    yield no(Problem.NEEDS_TARGET, request.describe());
                }
                if (target == caster) {
                    yield no(Problem.TARGET_IS_CASTER, null);
                }
                if (!target.isAlive() || target.isRemoved() || target.level() != caster.level()) {
                    yield no(Problem.TARGET_INVALID, null);
                }
                // Surrendered target veto (Mob Compatibility §9 R14).
                if (HostPolicyHooks.mobCompat().map(h -> h.isSurrendered(target) || h.isCalmlySurrendered(target) || h.isProxy(target)).orElse(false)) {
                    yield no(Problem.TARGET_PROTECTED, "target is surrendered or a proxy");
                }
                if (!adapter.canCastAt(caster, target)) {
                    yield no(Problem.TARGET_PROTECTED, null);
                }
                // Range bounds (inherited from installed entry, or 0..24 for author-only detached attacks, §7 R04).
                LoadoutEntry entry = request.entry();
                if (entry == null && request.source() != com.otectus.magicnpcs.api.event.MagicNpcCastEvent.CastSource.AI) {
                    NpcSpellAttackGoal goal = CasterReconciler.findSpellGoal(caster);
                    if (goal != null) {
                        entry = goal.findInstalledEntry(request.canonicalId());
                    }
                }
                double d2 = caster.distanceToSqr(target);
                if (entry != null) {
                    if (d2 > entry.maxRange() * entry.maxRange()
                            || (!releaseSubsetOnly && d2 < entry.minRange() * entry.minRange())) {
                        yield no(Problem.OUT_OF_RANGE, "target outside entry range");
                    }
                } else if (d2 > DETACHED_MAX_RANGE * DETACHED_MAX_RANGE) {
                    yield no(Problem.OUT_OF_RANGE, "target beyond 24-block detached attack limit");
                }
                if (MagicNpcsConfig.REQUIRE_LINE_OF_SIGHT.get() && !caster.getSensing().hasLineOfSight(target)) {
                    yield no(Problem.TARGET_NOT_VISIBLE, null);
                }
                // Friendly-fire corridor / blast clearance at BOTH selection/acceptance AND release (A07 / R05).
                boolean checkClearance = checkCorridor && MagicNpcsConfig.FRIENDLY_FIRE_CHECK.get()
                        && (adapter.tracksAllies() || MagicNpcsConfig.PROTECT_BYSTANDERS.get()
                        || ActorPolicy.classify(caster) == ActorPolicy.SubjectClass.MCA_RESIDENT
                        || ActorPolicy.classify(caster) == ActorPolicy.SubjectClass.VANILLA_VILLAGER
                        || ActorPolicy.classify(caster) == ActorPolicy.SubjectClass.RECRUIT);
                if (checkClearance) {
                    double safetyR = entry != null ? entry.safetyRadius()
                            : Math.max(CastRequest.DEFAULT_DETACHED_CLEARANCE, request.clearanceRadius());
                    LineOfFire.Geometry geom = SpellCompat.geometryOf(request.spell());
                    LineOfFire.Scan scan = LineOfFire.scanCached(caster, target, safetyR, adapter, geom);
                    if (!scan.clearAt(safetyR, geom)) {
                        yield no(Problem.LANE_BLOCKED, scan.overflowed()
                                ? "safety clearance query exceeded 64-entity cap"
                                : "protected ally or bystander in firing lane");
                    }
                }
                yield ok();
            }
        };
    }
}
