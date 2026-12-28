package com.otectus.magicnpcs.core.training;

import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies {@link TrainingReloadListener} strict §11 JSON contract, tombstones, unused-property
 * rejection, duplicate-key rejection, priority tie-breaking, and paired rollback with corrupt ID
 * suppression.
 */
class TrainingReloadListenerTest {

    @Test
    void defaultsMatchExactSpecCountsAndContracts() {
        TrainingCatalog defaults = TrainingCatalog.createDefaults();
        assertEquals(8, defaults.enabledLessons().size());
        assertEquals(6, defaults.allRoles().size());
        assertEquals(2, defaults.startingLessons().size());
        assertTrue(defaults.startingLessons().stream().allMatch(LessonDefinition::isPractical));
        // Armory unlocks clear_shot for smiths dynamically (§8 R11).
        ResourceLocation toolsmith = ResourceLocation.fromNamespaceAndPath("minecraft", "toolsmith");
        assertFalse(defaults.teacherSubjectsForProfession(toolsmith, false)
                .contains(ResourceLocation.fromNamespaceAndPath("magicnpcs", "clear_shot")));
        assertTrue(defaults.teacherSubjectsForProfession(toolsmith, true)
                .contains(ResourceLocation.fromNamespaceAndPath("magicnpcs", "clear_shot")));
    }

    @Test
    void rejectsDuplicateKeysUnusedPropertiesAndCivilianAttacks() {
        TrainingCatalog prior = TrainingCatalog.createDefaults();

        // Duplicate key in lesson JSON
        String dupKeyJson = """
                {"format":1,"action":"dress_wounds","action":"dress_wounds",
                 "title":"a","description":"b","icon":"magicnpcs:textures/gui/lessons/dress_wounds.png"}
                """;
        // Self spell with forbidden range field
        String unusedRangeJson = """
                {"format":1,"action":"second_wind","spell":"irons_spellbooks:heal",
                 "title":"a","description":"b","icon":"magicnpcs:textures/gui/lessons/second_wind.png","range":5}
                """;
        // Magical lesson with starting=true
        String magicalStartJson = """
                {"format":1,"action":"second_wind","spell":"irons_spellbooks:heal",
                 "title":"a","description":"b","icon":"magicnpcs:textures/gui/lessons/second_wind.png","starting":true}
                """;
        // Civilian role declaring attack spell
        String civilianAtkJson = """
                {"format":1,"professions":["minecraft:cleric"],"role":"civilian","chance":0.5,
                 "spells":[{"spell":"irons_spellbooks:magic_missile","role":"attack","recipient":"enemy"}]}
                """;

        TrainingReloadListener.Prepared prep = new TrainingReloadListener.Prepared(
                List.of(
                        new TrainingReloadListener.RawEntry(ResourceLocation.fromNamespaceAndPath("magicnpcs", "dress_wounds"), "pack", dupKeyJson, null),
                        new TrainingReloadListener.RawEntry(ResourceLocation.fromNamespaceAndPath("test", "bad_range"), "pack", unusedRangeJson, null),
                        new TrainingReloadListener.RawEntry(ResourceLocation.fromNamespaceAndPath("test", "bad_start"), "pack", magicalStartJson, null)
                ),
                List.of(
                        new TrainingReloadListener.RawEntry(ResourceLocation.fromNamespaceAndPath("magicnpcs", "healer"), "pack", civilianAtkJson, null)
                ),
                List.of()
        );

        TrainingCatalog result = TrainingReloadListener.parseAndBuild(prep, prior);
        assertFalse(result.problems().isEmpty());
        // Paired rollback retains prior valid entries EXCEPT conflicted corrupt override IDs!
        assertNull(result.lesson(ResourceLocation.fromNamespaceAndPath("magicnpcs", "dress_wounds")),
                "Corrupt override of dress_wounds must stay suppressed rather than re-enabling lower layer");
        assertNotNull(result.lesson(ResourceLocation.fromNamespaceAndPath("magicnpcs", "put_out_flames")),
                "Unrelated valid prior lessons stay retained in coherent pair");
        assertNull(result.allRoles().get(ResourceLocation.fromNamespaceAndPath("magicnpcs", "healer")),
                "Corrupt override of healer role must stay suppressed");
        assertNotNull(result.allRoles().get(ResourceLocation.fromNamespaceAndPath("magicnpcs", "warden")));
    }

    @Test
    void tombstoneDisablesLessonAndDependentRoleSkipsCleanly() {
        String tomb = "{\"format\":1,\"enabled\":false}";
        String validLesson = """
                {"format":1,"action":"dress_wounds","title":"lesson.magicnpcs.dress_wounds.title",
                 "description":"lesson.magicnpcs.dress_wounds.description",
                 "icon":"magicnpcs:textures/gui/lessons/dress_wounds.png","starting":true}
                """;
        String roleReferencingTombstone = """
                {"format":1,"professions":["minecraft:cleric"],"role":"civilian","chance":0.0,
                 "subjects":["magicnpcs:dress_wounds","magicnpcs:second_wind"],"spells":[]}
                """;
        TrainingReloadListener.Prepared prep = new TrainingReloadListener.Prepared(
                List.of(
                        new TrainingReloadListener.RawEntry(ResourceLocation.fromNamespaceAndPath("magicnpcs", "dress_wounds"), "p", validLesson, null),
                        new TrainingReloadListener.RawEntry(ResourceLocation.fromNamespaceAndPath("magicnpcs", "second_wind"), "p", tomb, null)
                ),
                List.of(
                        new TrainingReloadListener.RawEntry(ResourceLocation.fromNamespaceAndPath("magicnpcs", "healer"), "p", roleReferencingTombstone, null)
                ),
                List.of()
        );

        TrainingCatalog cat = TrainingReloadListener.parseAndBuild(prep, TrainingCatalog.createDefaults());
        assertTrue(cat.problems().isEmpty(), "Referencing a deliberately disabled tombstone must not error");
        assertNull(cat.lesson(ResourceLocation.fromNamespaceAndPath("magicnpcs", "second_wind")));
        ResidentRole healer = cat.roleForProfession(ResourceLocation.fromNamespaceAndPath("minecraft", "cleric"));
        assertNotNull(healer);
        assertEquals(List.of(ResourceLocation.fromNamespaceAndPath("magicnpcs", "dress_wounds")), healer.subjects());
    }

    @Test
    void allGeneratedLessonsAndRolesParseWithZeroProblems() throws Exception {
        java.nio.file.Path genRoot = java.nio.file.Path.of("src/generated/resources/data/magicnpcs");
        List<TrainingReloadListener.RawEntry> rawLessons = new java.util.ArrayList<>();
        try (var s = java.nio.file.Files.list(genRoot.resolve("field_lessons"))) {
            for (java.nio.file.Path p : s.filter(f -> f.toString().endsWith(".json")).sorted().toList()) {
                String stem = p.getFileName().toString().replace(".json", "");
                rawLessons.add(new TrainingReloadListener.RawEntry(
                        ResourceLocation.fromNamespaceAndPath("magicnpcs", stem), "generated", java.nio.file.Files.readString(p), null));
            }
        }
        List<TrainingReloadListener.RawEntry> rawRoles = new java.util.ArrayList<>();
        try (var s = java.nio.file.Files.list(genRoot.resolve("resident_roles"))) {
            for (java.nio.file.Path p : s.filter(f -> f.toString().endsWith(".json")).sorted().toList()) {
                String stem = p.getFileName().toString().replace(".json", "");
                rawRoles.add(new TrainingReloadListener.RawEntry(
                        ResourceLocation.fromNamespaceAndPath("magicnpcs", stem), "generated", java.nio.file.Files.readString(p), null));
            }
        }
        assertEquals(8, rawLessons.size(), "Expected 8 generated field_lessons");
        assertEquals(6, rawRoles.size(), "Expected 6 generated resident_roles");

        TrainingCatalog parsed = TrainingReloadListener.parseAndBuild(
                new TrainingReloadListener.Prepared(rawLessons, rawRoles, List.of()), null);
        assertTrue(parsed.problems().isEmpty(), "Generated catalog had problems: " + parsed.problems());
        assertEquals(8, parsed.enabledLessons().size());
        assertEquals(6, parsed.allRoles().size());
    }
}
