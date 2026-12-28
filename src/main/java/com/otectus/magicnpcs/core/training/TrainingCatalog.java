package com.otectus.magicnpcs.core.training;

import com.otectus.magicnpcs.core.loadout.LoadoutProblem;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Atomic, epoch-versioned snapshot of both {@code field_lessons} and {@code resident_roles}
 * catalogs (R09, §11).
 *
 * <p>Published as one coherent pair so reload errors never leave mixed old/new lessons and roles.
 */
public final class TrainingCatalog {

    private static final AtomicInteger EPOCH = new AtomicInteger(1);

    private static volatile TrainingCatalog current = createDefaults();

    private final int epoch;
    private final Map<ResourceLocation, LessonDefinition> allLessons;
    private final Map<ResourceLocation, LessonDefinition> enabledLessons;
    private final Map<ResourceLocation, ResidentRole> allRoles;
    private final Map<ResourceLocation, ResidentRole> winningRoleByProfession;
    private final List<CatalogProblem> problems;
    private final Set<ResourceLocation> suppressedLessonIds;
    private final Set<ResourceLocation> suppressedRoleIds;

    public record CatalogProblem(String catalog, ResourceLocation resourceId, String packId,
                                 LoadoutProblem problem) {
        public String describe() {
            return "[" + catalog + "] " + resourceId + " (" + packId + ") " + problem.describe();
        }
    }

    public TrainingCatalog(int epoch,
                           Map<ResourceLocation, LessonDefinition> allLessons,
                           Map<ResourceLocation, ResidentRole> allRoles,
                           List<CatalogProblem> problems,
                           Set<ResourceLocation> suppressedLessonIds,
                           Set<ResourceLocation> suppressedRoleIds) {
        this.epoch = epoch;
        this.allLessons = Map.copyOf(allLessons);
        Map<ResourceLocation, LessonDefinition> enabled = new LinkedHashMap<>();
        for (Map.Entry<ResourceLocation, LessonDefinition> e : allLessons.entrySet()) {
            if (e.getValue().enabled()) {
                enabled.put(e.getKey(), e.getValue());
            }
        }
        this.enabledLessons = Map.copyOf(enabled);
        this.allRoles = Map.copyOf(allRoles);
        this.suppressedLessonIds = Set.copyOf(suppressedLessonIds);
        this.suppressedRoleIds = Set.copyOf(suppressedRoleIds);

        List<CatalogProblem> allProblems = new ArrayList<>(problems);
        // Resolve winning role per profession: higher priority wins, then full ID ascending with conflict warning (§11).
        Map<ResourceLocation, List<ResidentRole>> byProf = new LinkedHashMap<>();
        for (ResidentRole role : allRoles.values()) {
            if (!role.enabled()) {
                continue;
            }
            for (ResourceLocation prof : role.professions()) {
                byProf.computeIfAbsent(prof, k -> new ArrayList<>()).add(role);
            }
        }
        Map<ResourceLocation, ResidentRole> winners = new LinkedHashMap<>();
        for (Map.Entry<ResourceLocation, List<ResidentRole>> e : byProf.entrySet()) {
            List<ResidentRole> contenders = e.getValue();
            contenders.sort(Comparator.comparingInt(ResidentRole::priority).reversed()
                    .thenComparing(r -> r.id().toString()));
            winners.put(e.getKey(), contenders.get(0));
            if (contenders.size() > 1 && contenders.get(0).priority() == contenders.get(1).priority()) {
                allProblems.add(new CatalogProblem("resident_roles", contenders.get(0).id(), "<resolved>",
                        LoadoutProblem.warning("ROLE_PRIORITY_CONFLICT", "/professions",
                                "profession " + e.getKey() + " matched multiple enabled roles at priority "
                                        + contenders.get(0).priority() + " (" + contenders.get(0).id()
                                        + " won over " + contenders.get(1).id() + " by id order)")));
            }
        }
        this.winningRoleByProfession = Map.copyOf(winners);
        this.problems = List.copyOf(allProblems);
    }

    public static TrainingCatalog createDefaults() {
        return new TrainingCatalog(
                1,
                LessonDefinition.builtInDefaults(),
                ResidentRole.builtInDefaults(),
                List.of(),
                Set.of(),
                Set.of());
    }

    public static TrainingCatalog current() {
        return current;
    }

    public static void publish(TrainingCatalog next) {
        if (next != null) {
            current = next;
        }
    }

    public static int nextEpoch() {
        return EPOCH.incrementAndGet();
    }

    public int epoch() { return epoch; }
    public Map<ResourceLocation, LessonDefinition> allLessons() { return allLessons; }
    public Map<ResourceLocation, LessonDefinition> enabledLessons() { return enabledLessons; }
    public Map<ResourceLocation, ResidentRole> allRoles() { return allRoles; }
    public Map<ResourceLocation, ResidentRole> winningRoleByProfession() { return winningRoleByProfession; }
    public List<CatalogProblem> problems() { return problems; }
    public Set<ResourceLocation> suppressedLessonIds() { return suppressedLessonIds; }
    public Set<ResourceLocation> suppressedRoleIds() { return suppressedRoleIds; }

    public LessonDefinition lesson(ResourceLocation id) {
        return id == null ? null : enabledLessons.get(id);
    }

    public LessonDefinition lessonIncludingDisabled(ResourceLocation id) {
        return id == null ? null : allLessons.get(id);
    }

    public ResidentRole roleForProfession(ResourceLocation professionId) {
        return professionId == null ? null : winningRoleByProfession.get(professionId);
    }

    /** Starting practical lessons automatically known by all players under current data (§6 & §11). */
    public List<LessonDefinition> startingLessons() {
        List<LessonDefinition> out = new ArrayList<>();
        for (LessonDefinition def : enabledLessons.values()) {
            if (def.starting() && def.isPractical()) {
                out.add(def);
            }
        }
        return Collections.unmodifiableList(out);
    }

    /**
     * Enabled lessons matching an observed action, sorted built-in ID first, then lowest enabled ID (§6 R07).
     */
    public List<LessonDefinition> lessonsForAction(LessonAction action) {
        if (action == null) {
            return List.of();
        }
        List<LessonDefinition> matches = new ArrayList<>();
        for (LessonDefinition def : enabledLessons.values()) {
            if (def.action() == action) {
                matches.add(def);
            }
        }
        ResourceLocation builtIn = action.builtInLessonId();
        matches.sort((a, b) -> {
            boolean aBuiltIn = builtIn.equals(a.id());
            boolean bBuiltIn = builtIn.equals(b.id());
            if (aBuiltIn != bBuiltIn) return aBuiltIn ? -1 : 1;
            return a.id().toString().compareTo(b.id().toString());
        });
        return matches;
    }

    /** Teacher subjects for a profession (used for both MCA residents and vanilla villager equivalents, §8 R11). */
    public List<ResourceLocation> teacherSubjectsForProfession(ResourceLocation professionId, boolean hasArmory) {
        if (professionId == null) {
            return List.of();
        }
        List<ResourceLocation> raw = new ArrayList<>();
        ResidentRole role = roleForProfession(professionId);
        if (role != null) {
            raw.addAll(role.subjects());
        } else if (ResourceLocation.fromNamespaceAndPath("minecraft", "fletcher").equals(professionId)) {
            raw.addAll(ResidentRole.vanillaFletcherSubjects());
        }
        // §8 R11: an armory lets the two smiths (toolsmith / weaponsmith) also teach Wait for an opening.
        if (hasArmory && (ResourceLocation.fromNamespaceAndPath("minecraft", "toolsmith").equals(professionId)
                || ResourceLocation.fromNamespaceAndPath("minecraft", "weaponsmith").equals(professionId))) {
            ResourceLocation clearShot = LessonAction.CLEAR_SHOT.builtInLessonId();
            if (!raw.contains(clearShot)) {
                raw.add(clearShot);
            }
        }
        List<ResourceLocation> enabled = new ArrayList<>(raw.size());
        for (ResourceLocation id : raw) {
            if (enabledLessons.containsKey(id)) {
                enabled.add(id);
            }
        }
        return enabled;
    }

    public Collection<LessonDefinition> orderedEnabledLessons() {
        List<LessonDefinition> list = new ArrayList<>(enabledLessons.values());
        list.sort(Comparator.comparingInt((LessonDefinition d) -> d.action().ordinal())
                .thenComparing(d -> d.id().toString()));
        return list;
    }
}
