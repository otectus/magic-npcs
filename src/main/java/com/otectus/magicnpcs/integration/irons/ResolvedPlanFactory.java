package com.otectus.magicnpcs.integration.irons;

import com.otectus.magicnpcs.config.MagicNpcsConfig;
import com.otectus.magicnpcs.core.SchoolData;
import com.otectus.magicnpcs.core.adapter.NpcAdapter;
import com.otectus.magicnpcs.core.adapter.NpcAdapters;
import com.otectus.magicnpcs.core.assignment.ActorPolicy;
import com.otectus.magicnpcs.core.assignment.AssignmentPlan;
import com.otectus.magicnpcs.core.assignment.HostPolicyHooks;
import com.otectus.magicnpcs.core.assignment.PlanResult;
import com.otectus.magicnpcs.core.assignment.StableSampler;
import com.otectus.magicnpcs.core.caster.CastIntent;
import com.otectus.magicnpcs.core.caster.RecipientPolicy;
import com.otectus.magicnpcs.core.caster.ReconcileResult;
import com.otectus.magicnpcs.core.loadout.LoadoutEntry;
import com.otectus.magicnpcs.core.loadout.LoadoutManager;
import com.otectus.magicnpcs.core.loadout.LoadoutResolution;
import com.otectus.magicnpcs.core.loadout.NativeAttackPolicy;
import com.otectus.magicnpcs.core.loadout.SpellcasterLoadout;
import com.otectus.magicnpcs.core.persistence.FieldRecords;
import com.otectus.magicnpcs.core.training.LessonDefinition;
import com.otectus.magicnpcs.core.training.ResidentRole;
import com.otectus.magicnpcs.core.training.TrainingCatalog;
import io.redspace.ironsspellbooks.api.registry.SchoolRegistry;
import io.redspace.ironsspellbooks.api.spells.AbstractSpell;
import io.redspace.ironsspellbooks.api.spells.SchoolType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.npc.Villager;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Builds an immutable {@link PlanResult} / {@link AssignmentPlan} for a mob (R02).
 *
 * <p>Used identically by read-only previews (Inspect, {@code /magicnpcs why}, Tome previews) and
 * actual commits ({@link CasterReconciler#reconcile}, {@code applySchool}). When {@code commit} is
 * {@code false}, this method guarantees ZERO NBT writes, ZERO SavedData writes, ZERO RNG draws on
 * {@code mob.getRandom()}, and ZERO world mutations.
 */
public final class ResolvedPlanFactory {

    private static final ResourceLocation NO_PROFESSION = ResourceLocation.fromNamespaceAndPath("minecraft", "none");
    private static final ResourceLocation PEACEFUL_PERSONALITY = ResourceLocation.fromNamespaceAndPath("mca", "peaceful");
    private static final AtomicLong CACHE_GENERATION = new AtomicLong(0L);

    private ResolvedPlanFactory() {}

    /**
     * Invalidate any cached resolved plan inputs and downstream spell pools on datapack/manifest
     * reload so removed or changed manifests take effect immediately.
     */
    public static void invalidateCaches() {
        CACHE_GENERATION.incrementAndGet();
        SchoolSpellPool.invalidateCaches();
    }

    /** Monotonic invalidation generation (for diagnostics and reload tests). */
    public static long cacheGeneration() {
        return CACHE_GENERATION.get();
    }

    /** Side-effect-free preview of the actor's current effective plan. */
    public static PlanResult preview(Mob mob) {
        return resolve(mob, null, false);
    }

    /** Side-effect-free preview of assigning a specific manual school to {@code mob}. */
    public static PlanResult previewManualSchool(Mob mob, ResourceLocation schoolId) {
        return resolve(mob, schoolId, false);
    }

    /** Commit-ready resolution (may persist sticky loadout pool/roll choices on AUTO). */
    public static PlanResult planForCommit(Mob mob) {
        return resolve(mob, null, true);
    }

    private static PlanResult resolve(Mob mob, ResourceLocation overrideManualSchool, boolean commit) {
        if (mob == null || mob.level().isClientSide()) {
            return PlanResult.inactive(
                    AssignmentPlan.inactive(AssignmentPlan.SourceKind.NONE, null, null, null),
                    ReconcileResult.ReasonCode.CLIENT_SIDE, "client side", false);
        }

        // 1. Hard actor eligibility gate (R01 / A01).
        ActorPolicy.EligibilityVerdict elig = ActorPolicy.checkEligibility(mob, true);
        if (!elig.allowed()) {
            return PlanResult.inactive(
                    AssignmentPlan.inactive(AssignmentPlan.SourceKind.NONE, null, null, null),
                    mapEligibilityReason(elig.code()), elig.detail(), false);
        }

        boolean fieldEligible = MagicNpcsConfig.fieldPracticalCare() && isFieldHelperCandidate(mob);
        FieldRecords.ActorRecord actorRec = peekActorRecord(mob);
        ResourceLocation activeLessonId = actorRec == null ? null : actorRec.equippedLesson();
        LessonDefinition activeLesson = activeLessonId == null
                ? null : TrainingCatalog.current().lesson(activeLessonId);
        ResourceLocation lessonSpellId = (activeLesson != null && activeLesson.isMagical())
                ? activeLesson.spell() : null;

        // 2. Master spellcasting switch.
        if (!MagicNpcsConfig.spellcastingEnabled()) {
            return PlanResult.inactive(
                    AssignmentPlan.inactive(AssignmentPlan.SourceKind.NONE, null, null, activeLessonId),
                    ReconcileResult.ReasonCode.MASTER_SWITCH_OFF, "general.enableSpellcasting is false",
                    fieldEligible);
        }

        boolean isMca = ActorPolicy.classify(mob) == ActorPolicy.SubjectClass.MCA_RESIDENT;
        ResourceLocation profession = currentProfession(mob, isMca);

        // 3. Explicit preview of a manual school request (no writes!).
        if (overrideManualSchool != null) {
            return buildManualSchoolPlan(mob, overrideManualSchool, isMca, profession,
                    activeLessonId, lessonSpellId, fieldEligible);
        }

        // 4. Persisted manual state (read safely without creating ForgeData, A20).
        SchoolData.Mode mode = SchoolData.mode(mob);
        if (mode == SchoolData.Mode.MANUAL_DISABLED) {
            return PlanResult.inactive(
                    AssignmentPlan.inactive(AssignmentPlan.SourceKind.MANUAL_STOP, null, null, activeLessonId),
                    ReconcileResult.ReasonCode.MANUAL_CLEARED, "stopped by hand", fieldEligible);
        }
        if (mode == SchoolData.Mode.MANUAL_SCHOOL) {
            ResourceLocation manualSchool = SchoolData.getSchool(mob);
            return buildManualSchoolPlan(mob, manualSchool, isMca, profession,
                    activeLessonId, lessonSpellId, fieldEligible);
        }

        // 5. AUTO: explicit datapack/built-in loadouts in existing tier and profession order.
        LoadoutResolution resolution = commit ? LoadoutManager.assign(mob) : LoadoutManager.peek(mob);
        SpellcasterLoadout explicitLoadout = resolution.loadout();
        if (explicitLoadout != null) {
            if (!MagicNpcsConfig.isBuiltinLoadoutEnabled(explicitLoadout.source())) {
                return PlanResult.inactive(
                        AssignmentPlan.inactive(AssignmentPlan.SourceKind.NONE, null, null, activeLessonId),
                        ReconcileResult.ReasonCode.SUPPRESSED,
                        "builtinLoadouts." + explicitLoadout.source().getPath() + " is off",
                        fieldEligible);
            }
            return finalizePlan(mob, AssignmentPlan.SourceKind.EXPLICIT_LOADOUT, explicitLoadout,
                    null, explicitLoadout.source(), null, activeLessonId, List.of(), isMca, fieldEligible);
        }
        if (resolution.status() == LoadoutResolution.Status.NOT_A_CASTER) {
            return PlanResult.inactive(
                    AssignmentPlan.inactive(AssignmentPlan.SourceKind.NONE, null, null, activeLessonId),
                    ReconcileResult.ReasonCode.NOT_A_CASTER, resolution.detail(), fieldEligible);
        }
        if (isDeliberatelySuppressed(resolution.status())) {
            return PlanResult.inactive(
                    AssignmentPlan.inactive(AssignmentPlan.SourceKind.NONE, null, null, activeLessonId),
                    ReconcileResult.ReasonCode.SUPPRESSED,
                    resolution.explain(EntityType.getKey(mob.getType())), fieldEligible);
        }
        // §7 R02: For MCA residents, if an applicable authored profession family exists whose conditions
        // failed, remain dormant instead of falling back to the curated default resident profile.
        if (isMca && resolution.status() == LoadoutResolution.Status.CONDITIONS_FAILED
                && profession != null && hasProfessionScopedLoadout(EntityType.getKey(mob.getType()), profession)) {
            return PlanResult.inactive(
                    AssignmentPlan.inactive(AssignmentPlan.SourceKind.NONE, null, null, activeLessonId),
                    ReconcileResult.ReasonCode.SUPPRESSED,
                    "profession-scoped MCA loadout conditions are not currently met", fieldEligible);
        }

        // 6. AUTO fallback: saved AUTO school (preserves pre-0.9.2 worlds), then MCA resident role or school roll.
        if (isMca) {
            return resolveMcaAutoPlan(mob, profession, activeLessonId, lessonSpellId, fieldEligible);
        }
        return resolveGenericSchoolAutoPlan(mob, profession, activeLessonId, lessonSpellId, commit, fieldEligible);
    }

    private static PlanResult buildManualSchoolPlan(Mob mob, ResourceLocation schoolId,
                                                    boolean isMca, ResourceLocation profession,
                                                    ResourceLocation activeLessonId,
                                                    ResourceLocation lessonSpellId,
                                                    boolean fieldEligible) {
        if (!MagicNpcsConfig.SCHOOLS_ENABLED.get()) {
            return PlanResult.inactive(
                    AssignmentPlan.inactive(AssignmentPlan.SourceKind.MANUAL_SCHOOL, schoolId, null, activeLessonId),
                    ReconcileResult.ReasonCode.MANUAL_SCHOOL_UNUSABLE, "schools.enableSchools is false", fieldEligible);
        }
        SchoolType school = schoolId == null ? null : SchoolRegistry.getSchool(schoolId);
        if (school == null) {
            return PlanResult.inactive(
                    AssignmentPlan.inactive(AssignmentPlan.SourceKind.MANUAL_SCHOOL, schoolId, null, activeLessonId),
                    ReconcileResult.ReasonCode.MANUAL_SCHOOL_UNUSABLE, "unknown school " + schoolId, fieldEligible);
        }
        if (!MagicNpcsConfig.allowedSchoolIds().contains(schoolId)) {
            return PlanResult.inactive(
                    AssignmentPlan.inactive(AssignmentPlan.SourceKind.MANUAL_SCHOOL, schoolId, null, activeLessonId),
                    ReconcileResult.ReasonCode.MANUAL_SCHOOL_UNUSABLE, "school " + schoolId + " is not in allowedSchools", fieldEligible);
        }
        SchoolSpellPool.BuiltSchool built = SchoolSpellPool.buildDetailed(school, mob, lessonSpellId);
        if (built == null) {
            return PlanResult.inactive(
                    AssignmentPlan.inactive(AssignmentPlan.SourceKind.MANUAL_SCHOOL, schoolId, null, activeLessonId),
                    ReconcileResult.ReasonCode.MANUAL_SCHOOL_UNUSABLE,
                    "school " + schoolId + " has no usable spells for this helper — run /magicnpcs school pool " + schoolId,
                    fieldEligible);
        }
        return finalizePlan(mob, AssignmentPlan.SourceKind.MANUAL_SCHOOL, built.loadout(),
                schoolId, built.loadout().source(), null, activeLessonId, built.basePicks(), isMca, fieldEligible);
    }

    private static PlanResult resolveMcaAutoPlan(Mob mob, ResourceLocation profession,
                                                 ResourceLocation activeLessonId,
                                                 ResourceLocation lessonSpellId,
                                                 boolean fieldEligible) {
        // Pre-0.9.2 world compatibility (§8 R11): imported valid AUTO school records keep their filtered school.
        if (MagicNpcsConfig.SCHOOLS_ENABLED.get()) {
            ResourceLocation savedSchool = SchoolData.getSchool(mob);
            if (savedSchool != null) {
                ResourceLocation rolledProf = SchoolData.getRolledProfession(mob);
                if (rolledProf == null || rolledProf.equals(profession)) {
                    SchoolType school = SchoolRegistry.getSchool(savedSchool);
                    if (school != null) {
                        SchoolSpellPool.BuiltSchool built = SchoolSpellPool.buildDetailed(school, mob, lessonSpellId);
                        if (built != null) {
                            return finalizePlan(mob, AssignmentPlan.SourceKind.AUTO_SCHOOL, built.loadout(),
                                    savedSchool, built.loadout().source(), null, activeLessonId,
                                    built.basePicks(), true, fieldEligible);
                        }
                    }
                }
            } else if (SchoolData.hasRolled(mob)) {
                ResourceLocation rolledProf = SchoolData.getRolledProfession(mob);
                if (rolledProf == null || rolledProf.equals(profession)) {
                    return PlanResult.inactive(
                            AssignmentPlan.inactive(AssignmentPlan.SourceKind.NONE, null, null, activeLessonId),
                            ReconcileResult.ReasonCode.NOT_A_CASTER, "saved non-caster for profession " + profession,
                            fieldEligible);
                }
            }
        }

        // Dedicated MCA curated resident profile (§8 R11). Never fall back to generic instanceof Villager!
        if (!MagicNpcsConfig.mcaAutoRoles()
                || !MagicNpcsConfig.SCHOOLS_ENABLED.get()
                || !MagicNpcsConfig.SCHOOLS_VILLAGERS_ENABLED.get()
                || profession == null || NO_PROFESSION.equals(profession)) {
            return PlanResult.inactive(
                    AssignmentPlan.inactive(AssignmentPlan.SourceKind.NONE, null, null, activeLessonId),
                    ReconcileResult.ReasonCode.NO_LOADOUT, "no active MCA resident role", fieldEligible);
        }

        ResidentRole role = TrainingCatalog.current().roleForProfession(profession);
        if (role == null || !role.enabled() || role.spells().isEmpty()) {
            return PlanResult.inactive(
                    AssignmentPlan.inactive(AssignmentPlan.SourceKind.NONE, null,
                            role == null ? null : role.id(), activeLessonId),
                    ReconcileResult.ReasonCode.NO_LOADOUT, "role has no automatic spell profile", fieldEligible);
        }

        // Defender role requires native MCA isGuard() at runtime (§11 R09).
        HostPolicyHooks.McaHook mca = HostPolicyHooks.mca().orElse(null);
        boolean isGuard = mca != null && mca.isGuard(mob);
        if (role.roleKind() == ResidentRole.RoleKind.DEFENDER && !isGuard) {
            return PlanResult.inactive(
                    AssignmentPlan.inactive(AssignmentPlan.SourceKind.NONE, null, role.id(), activeLessonId),
                    ReconcileResult.ReasonCode.SUPPRESSED, "defender role requires MCA isGuard()", fieldEligible);
        }

        // Effective probability = min(role.chance, schools.villagers.casterChance); 0 wins (§8 R11).
        double effectiveChance = Math.min(role.chance(), MagicNpcsConfig.SCHOOLS_VILLAGERS_CASTER_CHANCE.get());
        if (effectiveChance <= 0.0D) {
            return PlanResult.inactive(
                    AssignmentPlan.inactive(AssignmentPlan.SourceKind.NONE, null, role.id(), activeLessonId),
                    ReconcileResult.ReasonCode.NOT_A_CASTER, "resident profile chance is 0", fieldEligible);
        }

        long seed = actorSeed(mob);
        double draw = StableSampler.uniformDraw(seed, role.id(), profession, StableSampler.PURPOSE_ROLE_ELIGIBILITY);
        if (draw >= effectiveChance) {
            return PlanResult.inactive(
                    AssignmentPlan.inactive(AssignmentPlan.SourceKind.NONE, null, role.id(), activeLessonId),
                    ReconcileResult.ReasonCode.NOT_A_CASTER, "stable resident role roll declined", fieldEligible);
        }

        SpellcasterLoadout roleLoadout = role.toLoadout(EntityType.getKey(mob.getType()), profession);
        return finalizePlan(mob, AssignmentPlan.SourceKind.RESIDENT_ROLE, roleLoadout,
                null, role.loadoutSourceId(), role.id(), activeLessonId, List.of(), true, fieldEligible);
    }

    private static PlanResult resolveGenericSchoolAutoPlan(Mob mob, ResourceLocation profession,
                                                           ResourceLocation activeLessonId,
                                                           ResourceLocation lessonSpellId,
                                                           boolean commit, boolean fieldEligible) {
        if (!MagicNpcsConfig.SCHOOLS_ENABLED.get()) {
            return PlanResult.inactive(
                    AssignmentPlan.inactive(AssignmentPlan.SourceKind.NONE, null, null, activeLessonId),
                    ReconcileResult.ReasonCode.NO_LOADOUT, "schools disabled", fieldEligible);
        }
        NpcAdapter adapter = NpcAdapters.resolve(mob);
        boolean eligible = (mob instanceof Villager) || adapter.schoolAssignable(mob);
        if (!eligible) {
            return PlanResult.inactive(
                    AssignmentPlan.inactive(AssignmentPlan.SourceKind.NONE, null, null, activeLessonId),
                    ReconcileResult.ReasonCode.NO_LOADOUT, "not eligible for automatic schools", fieldEligible);
        }

        ResourceLocation schoolId = SchoolData.getSchool(mob);
        if (schoolId != null && mob instanceof Villager && NO_PROFESSION.equals(profession)) {
            // §7 R02: temporary minecraft:none has no default — suspend profession spells cleanly.
            return PlanResult.inactive(
                    AssignmentPlan.inactive(AssignmentPlan.SourceKind.NONE, null, null, activeLessonId),
                    ReconcileResult.ReasonCode.NO_LOADOUT, "villager currently has no profession", fieldEligible);
        }

        if (schoolId == null) {
            boolean profChanged = IronsSpellcasterHandler.professionChanged(mob);
            if (SchoolData.hasRolled(mob) && !profChanged) {
                // Check recruit rank-crossing: if a progression mob previously had level < minLevel it
                // wasn't marked non-caster; if it WAS marked non-caster, keep sticky unless rank/prof changed.
                return PlanResult.inactive(
                        AssignmentPlan.inactive(AssignmentPlan.SourceKind.NONE, null, null, activeLessonId),
                        ReconcileResult.ReasonCode.NOT_A_CASTER, "sticky non-caster", fieldEligible);
            }
            schoolId = deterministicAutoSchoolRoll(mob, adapter, profession, commit);
            if (schoolId == null) {
                return PlanResult.inactive(
                        AssignmentPlan.inactive(AssignmentPlan.SourceKind.NONE, null, null, activeLessonId),
                        ReconcileResult.ReasonCode.NOT_A_CASTER, "not selected for automatic school", fieldEligible);
            }
        }

        SchoolType school = SchoolRegistry.getSchool(schoolId);
        if (school == null) {
            return PlanResult.inactive(
                    AssignmentPlan.inactive(AssignmentPlan.SourceKind.AUTO_SCHOOL, schoolId, null, activeLessonId),
                    ReconcileResult.ReasonCode.NO_CASTABLE_SPELLS, "unknown school " + schoolId, fieldEligible);
        }
        SchoolSpellPool.BuiltSchool built = SchoolSpellPool.buildDetailed(school, mob, lessonSpellId);
        if (built == null) {
            return PlanResult.inactive(
                    AssignmentPlan.inactive(AssignmentPlan.SourceKind.AUTO_SCHOOL, schoolId, null, activeLessonId),
                    ReconcileResult.ReasonCode.NO_CASTABLE_SPELLS, "school " + schoolId + " has no usable spells",
                    fieldEligible);
        }
        return finalizePlan(mob, AssignmentPlan.SourceKind.AUTO_SCHOOL, built.loadout(),
                schoolId, built.loadout().source(), null, activeLessonId, built.basePicks(), false, fieldEligible);
    }

    /**
     * Deterministic AUTO school roll using {@link StableSampler} instead of {@code mob.getRandom()} (A03 / R02).
     * Persists the decision to {@link SchoolData} ONLY when {@code commit == true}.
     */
    private static ResourceLocation deterministicAutoSchoolRoll(Mob mob, NpcAdapter adapter,
                                                                ResourceLocation profession, boolean commit) {
        long seed = actorSeed(mob);
        List<ResourceLocation> allowed = new ArrayList<>(MagicNpcsConfig.allowedSchoolIds());
        if (allowed.isEmpty()) {
            return null;
        }
        allowed.sort(Comparator.comparing(ResourceLocation::toString));

        NpcAdapter.SchoolRollPolicy policy = adapter.schoolRollPolicy(mob);
        if (adapter.schoolAssignable(mob) && policy != null && policy.enabled()
                && adapter.level(mob) >= policy.minLevel()) {
            double draw = StableSampler.uniformDraw(seed, EntityType.getKey(mob.getType()), null,
                    StableSampler.PURPOSE_ELIGIBILITY);
            if (draw < policy.casterChance()) {
                ResourceLocation picked = pickProgressionSchoolDeterministic(mob, adapter, policy, allowed, seed);
                if (picked != null) {
                    if (commit) {
                        SchoolData.set(mob, picked);
                    }
                    return picked;
                }
            }
            if (commit) {
                SchoolData.markNonCaster(mob);
            }
            return null;
        }

        if (mob instanceof Villager && MagicNpcsConfig.SCHOOLS_VILLAGERS_ENABLED.get()) {
            if (profession == null || NO_PROFESSION.equals(profession)) {
                return null;
            }
            Map<ResourceLocation, List<ResourceLocation>> map =
                    MagicNpcsConfig.parsePairMap(MagicNpcsConfig.SCHOOLS_VILLAGERS_PROFESSION_SCHOOLS.get());
            List<ResourceLocation> opts = intersectSorted(map.get(profession), allowed);
            if (opts.isEmpty()) {
                if (!MagicNpcsConfig.SCHOOLS_VILLAGERS_UNMAPPED_RANDOM.get()) {
                    return null;
                }
                opts = allowed;
            }
            if (SchoolSpellPool.needsSupport(mob)) {
                List<ResourceLocation> usable = new ArrayList<>();
                for (ResourceLocation id : opts) {
                    SchoolType school = SchoolRegistry.getSchool(id);
                    if (school != null && SchoolSpellPool.hasSupportSpell(school)) {
                        usable.add(id);
                    }
                }
                if (!usable.isEmpty()) {
                    opts = usable;
                }
            }
            double draw = StableSampler.uniformDraw(seed, EntityType.getKey(mob.getType()), profession,
                    StableSampler.PURPOSE_ELIGIBILITY);
            if (commit) {
                SchoolData.setRolledProfession(mob, profession);
            }
            if (draw < MagicNpcsConfig.SCHOOLS_VILLAGERS_CASTER_CHANCE.get()) {
                ResourceLocation picked = StableSampler.pickOne(opts, seed, EntityType.getKey(mob.getType()),
                        profession, StableSampler.PURPOSE_SELECTION);
                if (picked != null) {
                    if (commit) {
                        SchoolData.set(mob, picked);
                    }
                    return picked;
                }
            }
            if (commit) {
                SchoolData.markNonCaster(mob);
            }
            return null;
        }
        return null;
    }

    private static ResourceLocation pickProgressionSchoolDeterministic(Mob mob, NpcAdapter adapter,
                                                                       NpcAdapter.SchoolRollPolicy policy,
                                                                       List<ResourceLocation> allowed,
                                                                       long seed) {
        String mode = policy.mode() == null ? "RANDOM" : policy.mode().toUpperCase(Locale.ROOT);
        return switch (mode) {
            case "BY_TYPE" -> {
                Map<ResourceLocation, List<ResourceLocation>> map =
                        MagicNpcsConfig.parsePairMap(policy.typeSchools());
                List<ResourceLocation> opts = intersectSorted(map.get(EntityType.getKey(mob.getType())), allowed);
                List<ResourceLocation> pool = opts.isEmpty() ? allowed : opts;
                yield StableSampler.pickOne(pool, seed, EntityType.getKey(mob.getType()), null,
                        StableSampler.PURPOSE_SELECTION);
            }
            case "BY_RANK" -> allowed.get(Math.floorMod(adapter.level(mob), allowed.size()));
            default -> StableSampler.pickOne(allowed, seed, EntityType.getKey(mob.getType()), null,
                    StableSampler.PURPOSE_SELECTION);
        };
    }

    private static PlanResult finalizePlan(Mob mob, AssignmentPlan.SourceKind sourceKind,
                                           SpellcasterLoadout rawLoadout, ResourceLocation schoolId,
                                           ResourceLocation sourceId, ResourceLocation roleId,
                                           ResourceLocation activeLessonId,
                                           List<ResourceLocation> baseSampledPicks,
                                           boolean isMca, boolean fieldEligible) {
        // Intersect role permissions (MCA civilians & mca:peaceful residents cannot use ATTACK entries, §8 R10/R11).
        boolean blockOffense = isMca && isMcaAttackBlocked(mob);
        List<LoadoutEntry> filteredEntries = new ArrayList<>();
        List<AssignmentPlan.EffectiveSpellSignature> signatures = new ArrayList<>();
        Set<ResourceLocation> seenCanonical = new HashSet<>();

        for (LoadoutEntry entry : rawLoadout.spells()) {
            if (blockOffense && entry.role() == LoadoutEntry.Role.ATTACK) {
                continue;
            }
            AbstractSpell spell = IronsBridge.getSpell(entry.spell());
            if (spell == null || !IronsBridge.isAllowedSpell(spell) || !SpellCompat.castableByMob(spell)) {
                continue;
            }
            ResourceLocation canonical = spell.getSpellResource();
            if (canonical == null) {
                canonical = entry.spell();
            }
            if (!seenCanonical.add(canonical)) {
                continue;
            }
            CastIntent resolvedIntent = RecipientPolicy.resolveIntent(canonical, entry.role(), entry.recipient());
            if (resolvedIntent == null) {
                continue;
            }
            // For RESIDENT_ROLE, apply configured school filters (allowedSchools, rarity/cast-type/level limits, §8 R11).
            if (sourceKind == AssignmentPlan.SourceKind.RESIDENT_ROLE
                    && !passesResidentRoleFilters(spell, entry)) {
                continue;
            }
            LoadoutEntry effectiveEntry = entry.recipient() == resolvedIntent ? entry : entry.withRecipient(resolvedIntent);
            filteredEntries.add(effectiveEntry);
            signatures.add(new AssignmentPlan.EffectiveSpellSignature(
                    canonical,
                    CastRequest.boundLevel(spell, effectiveEntry.level()),
                    effectiveEntry.weight(),
                    effectiveEntry.minRange(),
                    effectiveEntry.maxRange(),
                    effectiveEntry.safetyRadius(),
                    effectiveEntry.role(),
                    resolvedIntent.jsonValue(),
                    SpellCompat.categoryName(spell) + ":" + SpellCompat.provenanceOf(spell).name(),
                    effectiveEntry.cooldownTicks(),
                    effectiveEntry.cooldownMultiplier(),
                    effectiveEntry.castTimeTicks(),
                    effectiveEntry.castTimeMultiplier(),
                    effectiveEntry.windupTicks(),
                    effectiveEntry.requireHeldItem(),
                    effectiveEntry.requiredItems(),
                    effectiveEntry.requiredHand(),
                    effectiveEntry.condition() == null ? "" : effectiveEntry.condition().toString(),
                    effectiveEntry.castChance(),
                    effectiveEntry.phase()
            ));
        }

        if (filteredEntries.isEmpty()) {
            return PlanResult.inactive(
                    AssignmentPlan.inactive(sourceKind, schoolId, roleId, activeLessonId),
                    ReconcileResult.ReasonCode.NO_CASTABLE_SPELLS,
                    "loadout " + sourceId + " has no castable spells after safety and role filtering",
                    fieldEligible);
        }

        // §8 R10: MCA actors NEVER suppress native goals, NEVER get CasterMovementGoal, NEVER get self-defense!
        NativeAttackPolicy effectiveNative = isMca
                ? NativeAttackPolicy.YIELD
                : rawLoadout.nativeAttack();
        SpellcasterLoadout effectiveLoadout = new SpellcasterLoadout(
                rawLoadout.entityType(), rawLoadout.profession(), rawLoadout.maxMana(),
                rawLoadout.manaRegen(), filteredEntries, isMca ? null : rawLoadout.equipment(),
                rawLoadout.conditions(), rawLoadout.poolWeight(), rawLoadout.source(),
                rawLoadout.replace(), rawLoadout.enabled(), rawLoadout.tier(),
                rawLoadout.goalPriority(), effectiveNative, rawLoadout.casterChance(),
                rawLoadout.allowTraining(), rawLoadout.globalCastCooldownTicks(),
                rawLoadout.phases());

        int priority = effectiveLoadout.goalPriority() != null
                ? effectiveLoadout.goalPriority()
                : MagicNpcsConfig.castingGoalPriority();
        boolean usesLook = MagicNpcsConfig.castingGoalUsesLookFlag();
        boolean allowMove = !isMca;
        boolean allowSelfDefense = !isMca && (mob instanceof Villager)
                && MagicNpcsConfig.SCHOOLS_VILLAGERS_SELF_DEFENSE.get();
        boolean suppressNative = !isMca && effectiveNative == NativeAttackPolicy.SUPPRESS;
        double desiredMaxMana = CasterReconciler.desiredMaxMana(mob, effectiveLoadout.maxMana());
        double desiredRegen = effectiveLoadout.manaRegen();

        String fingerprint = AssignmentPlan.computeFingerprint(
                sourceKind, schoolId, sourceId, roleId, activeLessonId,
                priority, usesLook, allowMove, allowSelfDefense, suppressNative,
                desiredMaxMana, desiredRegen, signatures,
                effectiveLoadout.globalCastCooldownTicks(), effectiveLoadout.phases());

        AssignmentPlan plan = new AssignmentPlan(
                sourceKind, effectiveLoadout, schoolId, sourceId, roleId, activeLessonId,
                priority, usesLook, allowMove, allowSelfDefense, suppressNative,
                desiredMaxMana, desiredRegen, signatures, baseSampledPicks, fingerprint);

        return PlanResult.active(plan, fieldEligible, List.of("install:" + sourceKind.name().toLowerCase(Locale.ROOT)));
    }

    private static boolean passesResidentRoleFilters(AbstractSpell spell, LoadoutEntry entry) {
        if (!spell.isEnabled()) {
            return false;
        }
        if (entry.role() == LoadoutEntry.Role.SUPPORT && !MagicNpcsConfig.SCHOOLS_INCLUDE_SUPPORT.get()) {
            return false;
        }
        var school = spell.getSchoolType();
        if (school != null && school.getId() != null
                && !MagicNpcsConfig.allowedSchoolIds().contains(school.getId())) {
            return false;
        }
        var ct = spell.getCastType();
        String ctName = ct == null ? "NONE" : ct.name();
        if (!MagicNpcsConfig.allowedCastTypes().contains(ctName)) {
            return false;
        }
        int lvl = CastRequest.boundLevel(spell, entry.level());
        if (lvl > MagicNpcsConfig.SCHOOLS_MAX_SPELL_LEVEL.get()) {
            return false;
        }
        try {
            var cap = io.redspace.ironsspellbooks.api.spells.SpellRarity.valueOf(
                    MagicNpcsConfig.SCHOOLS_MAX_RARITY.get().toUpperCase(Locale.ROOT));
            if (spell.getRarity(lvl).getValue() > cap.getValue()) {
                return false;
            }
        } catch (IllegalArgumentException ignored) {
            // default RARE
        }
        return true;
    }

    private static boolean isMcaAttackBlocked(Mob mob) {
        HostPolicyHooks.McaHook mca = HostPolicyHooks.mca().orElse(null);
        if (mca == null) {
            return true;
        }
        if (!mca.isGuard(mob)) {
            return true; // MCA civilians never attack even with a manual offensive school
        }
        return PEACEFUL_PERSONALITY.equals(mca.personalityId(mob)); // mca:peaceful opts out of added attacks
    }

    private static boolean hasProfessionScopedLoadout(ResourceLocation entityType, ResourceLocation profession) {
        for (SpellcasterLoadout l : LoadoutManager.loadoutsFor(entityType)) {
            if (profession.equals(l.profession())) {
                return true;
            }
        }
        return false;
    }

    private static boolean isFieldHelperCandidate(Mob mob) {
        ActorPolicy.SubjectClass cls = ActorPolicy.classify(mob);
        return cls == ActorPolicy.SubjectClass.VANILLA_VILLAGER
                || cls == ActorPolicy.SubjectClass.MCA_RESIDENT
                || cls == ActorPolicy.SubjectClass.RECRUIT;
    }

    private static ResourceLocation currentProfession(Mob mob, boolean isMca) {
        if (isMca) {
            return HostPolicyHooks.mca().map(h -> h.professionId(mob)).orElse(null);
        }
        if (mob instanceof Villager v) {
            return BuiltInRegistries.VILLAGER_PROFESSION.getKey(v.getVillagerData().getProfession());
        }
        return null;
    }

    private static FieldRecords.ActorRecord peekActorRecord(Mob mob) {
        if (mob.level() instanceof ServerLevel sl) {
            FieldRecords records = FieldRecords.get(sl);
            return records == null ? null : records.peekActor(mob.getUUID());
        }
        return null;
    }

    private static long actorSeed(Mob mob) {
        FieldRecords.ActorRecord rec = peekActorRecord(mob);
        if (rec != null) {
            return rec.seed();
        }
        long worldSeed = (mob.level() instanceof ServerLevel sl) ? sl.getSeed() : 0L;
        return StableSampler.initialActorSeed(mob.getUUID(), worldSeed);
    }

    private static List<ResourceLocation> intersectSorted(List<ResourceLocation> wanted,
                                                          List<ResourceLocation> allowed) {
        if (wanted == null || wanted.isEmpty()) {
            return List.of();
        }
        List<ResourceLocation> out = new ArrayList<>();
        for (ResourceLocation r : wanted) {
            if (allowed.contains(r) && !out.contains(r)) {
                out.add(r);
            }
        }
        out.sort(Comparator.comparing(ResourceLocation::toString));
        return out;
    }

    private static boolean isDeliberatelySuppressed(LoadoutResolution.Status status) {
        return switch (status) {
            case TYPE_DISABLED_BY_CONFIG, COMPAT_TOGGLE_OFF, ALL_LOADOUTS_DISABLED -> true;
            default -> false;
        };
    }

    private static ReconcileResult.ReasonCode mapEligibilityReason(ActorPolicy.EligibilityCode code) {
        return switch (code) {
            case CLIENT_SIDE -> ReconcileResult.ReasonCode.CLIENT_SIDE;
            case FRAMEWORK_REFUSED -> ReconcileResult.ReasonCode.UNSUPPORTED_NPC_FRAMEWORK;
            case TYPE_DISABLED, NAMESPACE_DISABLED, MCA_QUARANTINED, NATIVE_CASTER,
                    PROXY_QUARANTINED, CUSTODY_OR_RESTRAINED, NOT_ADULT,
                    SPECIAL_PROFESSION_EXCLUDED -> ReconcileResult.ReasonCode.SUPPRESSED;
            default -> ReconcileResult.ReasonCode.NO_LOADOUT;
        };
    }
}
