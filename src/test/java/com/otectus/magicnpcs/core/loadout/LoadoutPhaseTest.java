package com.otectus.magicnpcs.core.loadout;

import com.google.gson.JsonParser;
import com.otectus.magicnpcs.core.caster.CastIntent;
import com.otectus.magicnpcs.core.caster.RecipientPolicy;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure JVM tests for Phase B1 (F-02): inverse HP conditions ({@code self_hp_at_or_above},
 * {@code target_hp_at_or_above}), contradictory range rejection, optional declarative encounter
 * {@link LoadoutPhase}s, hysteresis/once latches, and the standalone {@code 11_phased_boss} sample.
 */
class LoadoutPhaseTest {

    private static final ResourceLocation SOURCE = new ResourceLocation("testpack", "phased_boss");
    private static final RegistryChecks ALL_PRESENT =
            RegistryChecks.of(id -> true, id -> true, id -> true, ns -> true);

    private static LoadoutRecord parse(String json) {
        return LoadoutParser.parse(SOURCE, JsonParser.parseString(json), "testpack",
                LoadoutSourceTier.DATAPACK, false, null, null, ALL_PRESENT);
    }

    private static boolean hasProblem(LoadoutRecord record, String code) {
        return record.problems().stream().anyMatch(p -> code.equals(p.code()));
    }

    @Test
    void inverseHpConditionsParseAndRejectContradictoryRanges() {
        LoadoutRecord ok = parse("""
                {
                  "entity_type": "minecraft:wither_skeleton",
                  "spells": [
                    {
                      "spell": "irons_spellbooks:magic_missile",
                      "role": "attack",
                      "condition": { "self_hp_at_or_above": 0.5, "self_hp_below": 0.9 }
                    },
                    {
                      "spell": "irons_spellbooks:firebolt",
                      "role": "attack",
                      "condition": { "target_hp_at_or_above": 0.25, "target_hp_below": 0.75 }
                    }
                  ]
                }""");
        assertEquals(LoadoutRecord.Status.ACTIVE, ok.status());
        assertNotNull(ok.loadout());
        CastCondition c0 = ok.loadout().spells().get(0).condition();
        assertEquals(0.5, c0.selfHpAtOrAbove());
        assertEquals(0.9, c0.selfHpBelow());
        assertTrue(c0.hasSelfHealthGate(), "self_hp_below still establishes a wounded self-health gate");

        LoadoutRecord onlyFloor = parse("""
                {
                  "entity_type": "minecraft:wither_skeleton",
                  "spells": [
                    {
                      "spell": "irons_spellbooks:heal",
                      "role": "support",
                      "condition": { "self_hp_at_or_above": 0.5 }
                    }
                  ]
                }""");
        assertEquals(LoadoutRecord.Status.ACTIVE, onlyFloor.status());
        assertFalse(onlyFloor.loadout().spells().get(0).condition().hasSelfHealthGate(),
                "self_hp_at_or_above alone must NEVER bypass the out-of-combat idle support hurt gate");

        LoadoutRecord badSelf = parse("""
                {
                  "entity_type": "minecraft:wither_skeleton",
                  "spells": [
                    {
                      "spell": "irons_spellbooks:magic_missile",
                      "role": "attack",
                      "condition": { "self_hp_at_or_above": 0.6, "self_hp_below": 0.5 }
                    }
                  ]
                }""");
        assertEquals(LoadoutRecord.Status.REJECTED, badSelf.status());
        assertTrue(hasProblem(badSelf, "CONTRADICTORY_HP_RANGE"));

        LoadoutRecord equalBounds = parse("""
                {
                  "entity_type": "minecraft:wither_skeleton",
                  "spells": [
                    {
                      "spell": "irons_spellbooks:magic_missile",
                      "role": "attack",
                      "condition": { "target_hp_at_or_above": 0.5, "target_hp_below": 0.5 }
                    }
                  ]
                }""");
        assertEquals(LoadoutRecord.Status.REJECTED, equalBounds.status());
        assertTrue(hasProblem(equalBounds, "CONTRADICTORY_HP_RANGE"));
    }

    @Test
    void phaseValidationCatchesMissingDuplicateUnknownAndBadHysteresis() {
        LoadoutRecord dup = parse("""
                {
                  "entity_type": "minecraft:wither_skeleton",
                  "phases": [
                    { "id": "enraged", "priority": 5 },
                    { "id": "enraged", "priority": 10 }
                  ],
                  "spells": [ { "spell": "irons_spellbooks:magic_missile", "phase": "enraged" } ]
                }""");
        assertEquals(LoadoutRecord.Status.REJECTED, dup.status());
        assertTrue(hasProblem(dup, "DUPLICATE_PHASE_ID"));

        LoadoutRecord unknownRef = parse("""
                {
                  "entity_type": "minecraft:wither_skeleton",
                  "phases": [ { "id": "phase_one", "priority": 1 } ],
                  "spells": [ { "spell": "irons_spellbooks:magic_missile", "phase": "missing_phase" } ]
                }""");
        assertEquals(LoadoutRecord.Status.REJECTED, unknownRef.status());
        assertTrue(hasProblem(unknownRef, "UNKNOWN_PHASE_REF"));

        LoadoutRecord badHyst = parse("""
                {
                  "entity_type": "minecraft:wither_skeleton",
                  "phases": [ { "id": "enraged", "hysteresis": 0.9 } ],
                  "spells": [ { "spell": "irons_spellbooks:magic_missile", "phase": "enraged" } ]
                }""");
        assertEquals(LoadoutRecord.Status.REJECTED, badHyst.status());
        assertTrue(hasProblem(badHyst, "BAD_PHASE_HYSTERESIS"));
    }

    @Test
    void resolvePureRespectsPriorityTieBreakHysteresisAndOnceLatch() {
        LoadoutPhase p1 = new LoadoutPhase("phase_one", 1,
                new CastCondition(null, 0.5, null, null, null, null, null, null),
                false, 0.0, null, 35);
        LoadoutPhase p2 = new LoadoutPhase("enraged", 10,
                new CastCondition(0.5, null, null, null, null, null, null, null),
                false, 0.1, 0.8, 20);
        LoadoutPhase p2Tie = new LoadoutPhase("enraged_tie", 10,
                new CastCondition(0.5, null, null, null, null, null, null, null),
                false, 0.0, null, null);

        List<LoadoutPhase> phases = List.of(p1, p2, p2Tie);

        // At 75% HP: phase_one wins.
        assertEquals("phase_one",
                LoadoutPhase.resolvePure(phases, null, Set.of(), 0.75, 1.0, null).id());

        // Below 50% HP: higher priority wins; declaration order breaks priority-10 tie in favor of "enraged".
        assertEquals("enraged",
                LoadoutPhase.resolvePure(phases, "phase_one", Set.of(), 0.45, 1.0, null).id());

        // Hysteresis 0.1 keeps "enraged" active when healed to 55% (< 0.5 + 0.1 = 0.6).
        assertEquals("enraged",
                LoadoutPhase.resolvePure(phases, "enraged", Set.of(), 0.55, 1.0, null).id());

        // Healing above 60% exits non-once "enraged" back to "phase_one".
        assertEquals("phase_one",
                LoadoutPhase.resolvePure(phases, "enraged", Set.of(), 0.65, 1.0, null).id());

        // With once=true and latched, even healing to 100% keeps the latched phase active.
        LoadoutPhase latchedP2 = new LoadoutPhase("enraged", 10,
                new CastCondition(0.5, null, null, null, null, null, null, null),
                true, 0.1, 0.8, 20);
        assertEquals("enraged",
                LoadoutPhase.resolvePure(List.of(p1, latchedP2), "enraged", Set.of("enraged"), 1.0, 1.0, null).id());
    }

    @Test
    void offensiveSpellInSupportRoleIsStrictlyRefusedNeverRetargeted() {
        CastIntent intent = RecipientPolicy.resolveIntent(
                new ResourceLocation("irons_spellbooks", "magic_missile"),
                LoadoutEntry.Role.SUPPORT, null);
        assertNull(intent, "offensive spell under role=support must never resolve to ATTACK or SELF");
    }

    @Test
    void standalonePhasedBossSampleParsesCleanlyAndTransitionsDeterministically() throws Exception {
        Path sample = Path.of("datapack_samples/11_phased_boss/data/phased_boss/spellcasters/wither_skeleton_boss.json");
        assertTrue(Files.exists(sample), "expected standalone phased boss sample at " + sample.toAbsolutePath());
        String json = Files.readString(sample);
        LoadoutRecord rec = parse(json);
        assertEquals(LoadoutRecord.Status.ACTIVE, rec.status(),
                "11_phased_boss sample must parse cleanly: " + rec.problems());
        assertFalse(rec.hasErrors());
        SpellcasterLoadout loadout = rec.loadout();
        assertNotNull(loadout);
        assertEquals(30, loadout.globalCastCooldownTicks());
        assertEquals(2, loadout.phases().size());
        assertEquals(5, loadout.spells().size());

        LoadoutPhase atFull = LoadoutPhase.resolvePure(loadout.phases(), null, Set.of(), 1.0, 1.0, null);
        assertEquals("phase_one", atFull.id());

        LoadoutPhase belowHalf = LoadoutPhase.resolvePure(loadout.phases(), "phase_one", Set.of(), 0.45, 1.0, null);
        assertEquals("enraged", belowHalf.id());
        assertTrue(belowHalf.once());
        assertEquals(0.8, belowHalf.cooldownMultiplier());
        assertEquals(20, belowHalf.globalCastCooldownTicks());

        LoadoutPhase healedWhileLatched = LoadoutPhase.resolvePure(
                loadout.phases(), "enraged", Set.of("enraged"), 0.85, 1.0, null);
        assertEquals("enraged", healedWhileLatched.id());
    }

    /** MN-AUD-007: equal-priority sticky/latched phases do not flicker back to an earlier declaration-order sibling. */
    @Test
    void equalPriorityStickyAndLatchedPhasesDoNotFlickerToEarlierSibling() {
        LoadoutPhase firstSibling = new LoadoutPhase("first_p10", 10,
                new CastCondition(null, null, null, null, null, null, null, null),
                false, 0.0, null, null);
        LoadoutPhase secondHysteretic = new LoadoutPhase("second_p10", 10,
                new CastCondition(0.5, null, null, null, null, null, null, null),
                true, 0.1, 0.8, null);
        List<LoadoutPhase> phases = List.of(firstSibling, secondHysteretic);

        // Once "second_p10" is active or latched, equal priority 10 must retain it over earlier "first_p10".
        assertEquals("second_p10",
                LoadoutPhase.resolvePure(phases, "second_p10", Set.of(), 0.55, 1.0, null).id());
        assertEquals("second_p10",
                LoadoutPhase.resolvePure(phases, "first_p10", Set.of("second_p10"), 0.90, 1.0, null).id());
    }

    /** MN-AUD-011 / MN-AUD-025: every spellcaster JSON across all 12 datapack samples parses cleanly and honors RecipientPolicy. */
    @Test
    void allTwelveDatapackSampleLoadoutsParseCleanlyAndHonorRecipientPolicy() throws Exception {
        Path samplesRoot = Path.of("datapack_samples");
        assertTrue(Files.isDirectory(samplesRoot), "expected datapack_samples directory");
        List<Path> files;
        try (var walk = Files.walk(samplesRoot)) {
            files = walk.filter(p -> p.toString().endsWith(".json")
                            && p.toString().replace('\\', '/').contains("/spellcasters/"))
                    .sorted()
                    .toList();
        }
        assertTrue(files.size() >= 50, "expected >= 50 sample spellcaster JSON files, found " + files.size());

        for (Path p : files) {
            String rel = p.toString().replace('\\', '/');
            // 07_overrides_and_off_switches/data/magicnpcs/spellcasters/guard.json is a bare shadow stub.
            ResourceLocation inferredType = rel.endsWith("/data/magicnpcs/spellcasters/guard.json")
                    ? new ResourceLocation("guardvillagers", "guard")
                    : null;
            LoadoutRecord rec = LoadoutParser.parse(
                    new ResourceLocation("sample", p.getFileName().toString().replace(".json", "")),
                    JsonParser.parseString(Files.readString(p)),
                    rel,
                    LoadoutSourceTier.DATAPACK,
                    true,
                    inferredType,
                    null,
                    ALL_PRESENT);
            assertFalse(rec.hasErrors(), "Sample loadout has errors (" + rel + "): " + rec.problems());
            if (rec.loadout() != null) {
                for (LoadoutEntry entry : rec.loadout().spells()) {
                    if (entry.role() == LoadoutEntry.Role.SUPPORT) {
                        assertNotNull(RecipientPolicy.resolveIntent(entry.spell(), entry.role(), entry.recipient()),
                                "Sample " + rel + " assigns non-support/hazard spell " + entry.spell()
                                        + " under role='support'");
                    }
                }
            }
        }
    }
}
