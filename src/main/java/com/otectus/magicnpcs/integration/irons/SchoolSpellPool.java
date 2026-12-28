package com.otectus.magicnpcs.integration.irons;

import com.otectus.magicnpcs.config.MagicNpcsConfig;
import com.otectus.magicnpcs.core.assignment.ActorPolicy;
import com.otectus.magicnpcs.core.assignment.HostPolicyHooks;
import com.otectus.magicnpcs.core.assignment.StableSampler;
import com.otectus.magicnpcs.core.caster.CastIntent;
import com.otectus.magicnpcs.core.caster.RecipientPolicy;
import com.otectus.magicnpcs.core.diag.SchoolPoolReport;
import com.otectus.magicnpcs.core.loadout.LoadoutEntry;
import com.otectus.magicnpcs.core.loadout.SpellcasterLoadout;
import com.otectus.magicnpcs.core.persistence.FieldRecords;
import io.redspace.ironsspellbooks.api.registry.SchoolRegistry;
import io.redspace.ironsspellbooks.api.registry.SpellRegistry;
import io.redspace.ironsspellbooks.api.spells.AbstractSpell;
import io.redspace.ironsspellbooks.api.spells.CastType;
import io.redspace.ironsspellbooks.api.spells.SchoolType;
import io.redspace.ironsspellbooks.api.spells.SpellRarity;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.npc.Villager;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Builds a deterministic {@link SpellcasterLoadout} from an Iron's {@link SchoolType} (R02, R05, A03, A12).
 *
 * <p>Eliminates entity RNG ({@code mob.getRandom()}) entirely: delegates to {@link StableSampler}
 * using the actor's persisted seed and previous picks, excludes hazardous support spells from
 * generated passive pools, distinguishes non-attacking civilians from MCA guards/combatants, and
 * supports read-only previewing without writing any state.
 */
public final class SchoolSpellPool {
    private static final String[] SUPPORT_KEYWORDS =
            {"heal", "cure", "blessing", "regen", "haste", "shield", "ward", "fortify"};

    private static final AtomicLong CACHE_GENERATION = new AtomicLong(0L);
    private static final Map<ResourceLocation, SchoolPoolReport> REPORT_CACHE = new ConcurrentHashMap<>();

    private SchoolSpellPool() {}

    /**
     * Drop any cached school-pool reports and advance the pool generation on datapack/manifest
     * reload so removed or changed spell manifests take effect immediately.
     */
    public static void invalidateCaches() {
        REPORT_CACHE.clear();
        CACHE_GENERATION.incrementAndGet();
    }

    /** Monotonic cache invalidation generation (for diagnostics and reload tests). */
    public static long cacheGeneration() {
        return CACHE_GENERATION.get();
    }

    /** Result of building a school loadout, including the base sampled picks to persist on commit. */
    public record BuiltSchool(SpellcasterLoadout loadout, List<ResourceLocation> basePicks) {}

    /**
     * Build a deterministic loadout for {@code school} on {@code mob} without mutating {@code mob} or
     * consuming combat RNG. Existing callers continue to work cleanly.
     */
    public static SpellcasterLoadout buildLoadout(SchoolType school, Mob mob) {
        BuiltSchool built = buildDetailed(school, mob, null);
        return built == null ? null : built.loadout();
    }

    /**
     * Build a deterministic school loadout with optional active-lesson spell substitution and
     * persisted-pick retention. Completely read-only: caller persists {@code basePicks} on commit.
     */
    public static BuiltSchool buildDetailed(SchoolType school, Mob mob, ResourceLocation lessonSpellId) {
        List<StableSampler.Candidate> candidates = candidates(school, null, lessonSpellId);
        if (candidates.isEmpty()) {
            return null;
        }
        boolean nonAttacker = needsSupport(mob);
        // If this actor cannot attack (e.g. civilian villager / MCA civilian), a school with zero
        // usable support spells cannot produce a functional caster (A12).
        if (nonAttacker && candidates.stream().noneMatch(StableSampler.Candidate::usableSupport)) {
            return null;
        }
        // For non-attacking civilians, filter out ATTACK entries when selecting so we never hand a
        // peaceful MCA civilian offensive combat spells on a manual school (§8 R10 / §8 R11).
        List<StableSampler.Candidate> effectivePool = candidates;
        if (nonAttacker && isMcaCivilian(mob)) {
            effectivePool = candidates.stream()
                    .filter(StableSampler.Candidate::usableSupport)
                    .toList();
            if (effectivePool.isEmpty()) {
                return null;
            }
        }

        long worldSeed = (mob.level() instanceof ServerLevel sl) ? sl.getSeed() : 0L;
        long actorSeed = StableSampler.initialActorSeed(mob.getUUID(), worldSeed);
        List<ResourceLocation> previousPicks = List.of();
        if (mob.level() instanceof ServerLevel sl) {
            FieldRecords records = FieldRecords.get(sl);
            if (records != null) {
                FieldRecords.ActorRecord ar = records.peekActor(mob.getUUID());
                if (ar != null) {
                    actorSeed = ar.seed();
                    previousPicks = ar.sampledPicks(school.getId());
                }
            }
        }
        ResourceLocation profession = professionForSeed(mob);
        int want = Math.min(MagicNpcsConfig.SCHOOLS_SPELLS_PER_SCHOOL.get(), effectivePool.size());

        StableSampler.SampleResult sampled = StableSampler.sample(
                effectivePool, want, previousPicks, actorSeed, school.getId(), profession,
                nonAttacker, lessonSpellId);
        if (sampled.effectivePicks().isEmpty()) {
            return null;
        }

        double maxRange = MagicNpcsConfig.SCHOOLS_ATTACK_MAX_RANGE.get();
        List<LoadoutEntry> spells = new ArrayList<>(sampled.effectivePicks().size());
        for (StableSampler.Candidate c : sampled.effectivePicks()) {
            CastIntent recipient = RecipientPolicy.resolveIntent(c.canonicalId(), c.role(), null);
            if (c.role() == LoadoutEntry.Role.SUPPORT && recipient == null) {
                continue; // never turn a rejected support spell into an attack (§7 R05)
            }
            com.otectus.magicnpcs.core.spell.SpellCapability cap = SpellManifest.capabilityOf(c.canonicalId());
            boolean forwardGroundAoe = cap == com.otectus.magicnpcs.core.spell.SpellCapability.GROUND_AOE_FORWARD;
            double minRange = (recipient == CastIntent.ALLY) ? 2.0D : 0.0D;
            double range = switch (recipient == null ? CastIntent.ATTACK : recipient) {
                case ATTACK -> forwardGroundAoe ? Math.min(5.0D, maxRange) : maxRange;
                case ALLY -> Math.min(8.0D, maxRange);
                default -> 0.0D;
            };
            double safetyRadius = forwardGroundAoe ? 4.0D
                    : (cap == com.otectus.magicnpcs.core.spell.SpellCapability.TARGET_AREA ? 2.5D : 1.5D);
            Double allyRadius = (recipient == CastIntent.ALLY) ? 8.0D : null;
            Double allyThreshold = (recipient == CastIntent.ALLY) ? 0.5D : null;
            spells.add(new LoadoutEntry(c.canonicalId(), c.level(), c.weight(), minRange, range, safetyRadius,
                    c.role(), null, null, null, null, null, null, null, false, List.of(),
                    LoadoutEntry.HandRequirement.EITHER, recipient, allyThreshold, allyRadius,
                    LoadoutEntry.ResidentTrigger.ORDINARY, null));
        }
        if (spells.isEmpty()) {
            return null;
        }

        double baseMana = MagicNpcsConfig.SCHOOLS_BASE_MAX_MANA.get();
        double regen = MagicNpcsConfig.SCHOOLS_BASE_MANA_REGEN.get();
        SpellcasterLoadout loadout = new SpellcasterLoadout(
                EntityType.getKey(mob.getType()), null, baseMana, regen, spells,
                null, null, 1, ResourceLocation.fromNamespaceAndPath("magicnpcs", "school/" + school.getId().getPath()),
                false, true, com.otectus.magicnpcs.core.loadout.LoadoutSourceTier.BUILT_IN,
                null, com.otectus.magicnpcs.core.loadout.NativeAttackPolicy.COEXIST, null, true);

        List<ResourceLocation> baseIds = sampled.basePicks().stream()
                .map(StableSampler.Candidate::canonicalId)
                .toList();
        return new BuiltSchool(loadout, baseIds);
    }

    /**
     * Run the filter chain for {@code school} and record every decision, for diagnostics.
     */
    public static SchoolPoolReport report(SchoolType school) {
        List<SchoolPoolReport.Drop> drops = new ArrayList<>();
        List<StableSampler.Candidate> survivors = candidates(school, drops, null);
        List<SchoolPoolReport.Survivor> rows = new ArrayList<>(survivors.size());
        for (StableSampler.Candidate c : survivors) {
            rows.add(new SchoolPoolReport.Survivor(c.canonicalId().toString(), c.level(), c.rarity(),
                    c.role().name().toLowerCase(Locale.ROOT), c.weight()));
        }
        rows.sort(Comparator.comparing(SchoolPoolReport.Survivor::spellId));
        drops.sort(Comparator.comparing(SchoolPoolReport.Drop::spellId));
        SchoolPoolReport built = new SchoolPoolReport(
                school.getId(), rows.size() + drops.size(), List.copyOf(rows), List.copyOf(drops));
        if (school.getId() != null) {
            REPORT_CACHE.put(school.getId(), built);
        }
        return built;
    }

    /** Every allowed school's pool composition, for the once-per-reload summary. */
    public static List<SchoolPoolReport> reportAll() {
        List<SchoolPoolReport> out = new ArrayList<>();
        for (ResourceLocation id : MagicNpcsConfig.allowedSchoolIds()) {
            SchoolType school = SchoolRegistry.getSchool(id);
            if (school != null) {
                out.add(report(school));
            }
        }
        return out;
    }

    /**
     * True when {@code school} currently yields a legal candidate matching {@code canonicalSpellId}.
     * Used by the Teach UI to list compatible schools based on actual registry and filters (§6 R07).
     */
    public static boolean schoolContainsSpell(SchoolType school, ResourceLocation canonicalSpellId) {
        if (school == null || canonicalSpellId == null) {
            return false;
        }
        for (StableSampler.Candidate c : candidates(school, null, canonicalSpellId)) {
            if (canonicalSpellId.equals(c.canonicalId())) {
                return true;
            }
        }
        return false;
    }

    /**
     * The single filter chain shared by {@link #buildDetailed} and {@link #report}.
     *
     * <p>Per §7 R02: if a lesson spell is missing at the configured generated level solely because its
     * rarity at that level exceeds {@code maxRarity}, test the highest legal level down to the native
     * minimum before reporting no usable entry (never circumventing banned schools/spells/cast types/caps).
     */
    private static List<StableSampler.Candidate> candidates(SchoolType school,
                                                            List<SchoolPoolReport.Drop> drops,
                                                            ResourceLocation lessonSpellId) {
        SpellRarity rarityCap = parseRarity(MagicNpcsConfig.SCHOOLS_MAX_RARITY.get());
        int levelCap = MagicNpcsConfig.SCHOOLS_MAX_SPELL_LEVEL.get();
        boolean includeSupport = MagicNpcsConfig.SCHOOLS_INCLUDE_SUPPORT.get();
        boolean inverseRarity = MagicNpcsConfig.SCHOOLS_WEIGHTING_MODE.get().equalsIgnoreCase("INVERSE_RARITY");
        List<String> allowedCastTypes = MagicNpcsConfig.allowedCastTypes();

        List<StableSampler.Candidate> candidates = new ArrayList<>();
        for (AbstractSpell spell : spellsForSchool(school)) {
            ResourceLocation id = spell.getSpellResource();
            String spellId = id == null ? spell.getSpellName() : id.toString();
            if (!spell.isEnabled()) {
                drop(drops, spellId, "disabled in Iron's own spell config");
                continue;
            }
            CastType castType = spell.getCastType();
            String castTypeName = castType == null ? "NONE" : castType.name();
            if (!allowedCastTypes.contains(castTypeName)) {
                drop(drops, spellId, castTypeName + " cast type is not in schools.allowedCastTypes "
                        + allowedCastTypes);
                continue;
            }
            if (id == null) {
                drop(drops, spellId, "the spell has no registry id");
                continue;
            }
            if (!MagicNpcsConfig.isAllowed(id.toString())) {
                drop(drops, spellId, "excluded by spells.spellBlacklist / spellWhitelist");
                continue;
            }
            if (!SpellCompat.castableByMob(spell)) {
                drop(drops, spellId, SpellCompat.unsupportedReason(spell));
                continue;
            }
            int minLvl = Math.max(1, spell.getMinLevel());
            int maxAllowed = Math.max(minLvl, Math.min(spell.getMaxLevel(), levelCap));
            int level = maxAllowed;
            SpellRarity rarity = spell.getRarity(level);
            // §7 R02 level fallback for lesson/support spell if configured level exceeds rarityCap.
            if (rarity.getValue() > rarityCap.getValue()
                    && (id.equals(lessonSpellId) || RecipientPolicy.allowedInGeneratedSupport(id))) {
                int fallback = -1;
                for (int probe = maxAllowed - 1; probe >= minLvl; probe--) {
                    if (spell.getRarity(probe).getValue() <= rarityCap.getValue()) {
                        fallback = probe;
                        break;
                    }
                }
                if (fallback > 0) {
                    level = fallback;
                    rarity = spell.getRarity(level);
                }
            }
            if (rarity.getValue() > rarityCap.getValue()) {
                drop(drops, spellId, rarity.name() + " at level " + level
                        + " is above schools.maxRarity=" + rarityCap.name());
                continue;
            }

            boolean support = isSupport(id, spell);
            if (support && !includeSupport) {
                drop(drops, spellId, "support spell, and schools.includeSupportSpells is false");
                continue;
            }
            // §7 R05: exclude placement/damage/targeting/movement hazards from generated passive support.
            if (support && RecipientPolicy.isHazardExcluded(id)) {
                drop(drops, spellId, "excluded from generated passive support: " + RecipientPolicy.ruleFor(id).note());
                continue;
            }
            boolean usableSupport = support && RecipientPolicy.resolveIntent(id, LoadoutEntry.Role.SUPPORT, null) != null;
            if (support && !usableSupport) {
                drop(drops, spellId, "no safe reviewed support recipient binding for " + id);
                continue;
            }
            int weight = inverseRarity
                    ? Math.max(1, (SpellRarity.LEGENDARY.getValue() + 1) - rarity.getValue())
                    : 1;
            candidates.add(new StableSampler.Candidate(id, level, weight,
                    support ? LoadoutEntry.Role.SUPPORT : LoadoutEntry.Role.ATTACK,
                    usableSupport, rarity.name()));
        }
        return candidates;
    }

    /**
     * Distinguish roles accurately (A12): MCA guards and archers CAN fight via brain targets, so they
     * are NOT passive-only; MCA civilians and peaceful vanilla villagers (when selfDefense is off)
     * require a usable support spell.
     */
    public static boolean needsSupport(Mob mob) {
        if (ActorPolicy.classify(mob) == ActorPolicy.SubjectClass.MCA_RESIDENT) {
            return HostPolicyHooks.mca().map(h -> !h.isGuard(mob)).orElse(true);
        }
        return mob instanceof Villager && !MagicNpcsConfig.SCHOOLS_VILLAGERS_SELF_DEFENSE.get();
    }

    private static boolean isMcaCivilian(Mob mob) {
        return ActorPolicy.classify(mob) == ActorPolicy.SubjectClass.MCA_RESIDENT
                && HostPolicyHooks.mca().map(h -> !h.isGuard(mob)).orElse(true);
    }

    private static ResourceLocation professionForSeed(Mob mob) {
        if (ActorPolicy.classify(mob) == ActorPolicy.SubjectClass.MCA_RESIDENT) {
            return HostPolicyHooks.mca().map(h -> h.professionId(mob)).orElse(null);
        }
        if (mob instanceof Villager v) {
            return BuiltInRegistries.VILLAGER_PROFESSION.getKey(v.getVillagerData().getProfession());
        }
        return null;
    }

    /** @return true if this school currently yields at least one safe usable SUPPORT spell. */
    public static boolean hasSupportSpell(SchoolType school) {
        for (StableSampler.Candidate c : candidates(school, null, null)) {
            if (c.usableSupport()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Query Iron's spells for {@code school} without poisoning {@code SpellRegistry.SCHOOLS_TO_SPELLS}
     * if called before {@code SpellConfigManager} has loaded per-spell config holders.
     */
    private static List<AbstractSpell> spellsForSchool(SchoolType school) {
        if (school == null) {
            return List.of();
        }
        if (isSpellConfigInitialized()) {
            return SpellRegistry.getSpellsForSchool(school);
        }
        ResourceLocation schoolId = school.getId();
        if (schoolId == null) {
            return List.of();
        }
        List<AbstractSpell> fallback = new ArrayList<>();
        for (AbstractSpell spell : SpellRegistry.REGISTRY) {
            if (spell == null || spell == SpellRegistry.none()) {
                continue;
            }
            var def = spell.getDefaultConfig();
            if (def != null && schoolId.equals(def.schoolResource)) {
                fallback.add(spell);
            }
        }
        return fallback;
    }

    private static boolean isSpellConfigInitialized() {
        SchoolType seen = null;
        int count = 0;
        for (AbstractSpell spell : SpellRegistry.REGISTRY) {
            if (spell == null || spell == SpellRegistry.none()) {
                continue;
            }
            count++;
            SchoolType st = spell.getSchoolType();
            if (seen == null) {
                seen = st;
            } else if (st != seen) {
                return true;
            }
        }
        return count <= 1;
    }

    private static void drop(List<SchoolPoolReport.Drop> drops, String spellId, String reason) {
        if (drops != null) {
            drops.add(new SchoolPoolReport.Drop(spellId, reason));
        }
    }

    /**
     * Authoritative classification: configured {@code schools.supportSpellIds} and reviewed
     * {@link RecipientPolicy} come first. A guessed keyword is a diagnostic hint only (§7 R05)
     * and never overrides an offensive {@code TARGET_ENTITY} spell or a reviewed non-support rule.
     */
    private static boolean isSupport(ResourceLocation id, AbstractSpell spell) {
        RecipientPolicy.Rule rule = RecipientPolicy.ruleFor(id);
        if (rule.classification() != RecipientPolicy.Classification.UNREVIEWED) {
            return true;
        }
        if (MagicNpcsConfig.isSupportSpellId(id.toString())) {
            return true;
        }
        if (SpellCompat.requiresTargetEntity(spell)) {
            return false;
        }
        String name = spell.getSpellName().toLowerCase(Locale.ROOT);
        for (String kw : SUPPORT_KEYWORDS) {
            if (name.contains(kw)) {
                return true;
            }
        }
        return false;
    }

    private static SpellRarity parseRarity(String s) {
        try {
            return SpellRarity.valueOf(s.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return SpellRarity.RARE;
        }
    }
}
