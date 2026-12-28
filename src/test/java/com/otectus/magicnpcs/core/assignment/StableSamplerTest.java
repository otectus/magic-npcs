package com.otectus.magicnpcs.core.assignment;

import com.otectus.magicnpcs.core.loadout.LoadoutEntry;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for R02 / A03 / Q05 / Q06: deterministic sampling, stability across 100 calls,
 * weight-change retention, invalid-pick replacement, non-attacker support preservation, and
 * separate lesson substitution.
 */
class StableSamplerTest {

    private static final ResourceLocation HOLY = ResourceLocation.fromNamespaceAndPath("irons_spellbooks", "holy");
    private static final ResourceLocation CLERIC = ResourceLocation.fromNamespaceAndPath("minecraft", "cleric");
    private static final ResourceLocation HEAL = ResourceLocation.fromNamespaceAndPath("irons_spellbooks", "heal");
    private static final ResourceLocation BLESSING = ResourceLocation.fromNamespaceAndPath("irons_spellbooks", "blessing_of_life");
    private static final ResourceLocation GUIDING = ResourceLocation.fromNamespaceAndPath("irons_spellbooks", "guiding_bolt");
    private static final ResourceLocation SUNBEAM = ResourceLocation.fromNamespaceAndPath("irons_spellbooks", "sunbeam");
    private static final ResourceLocation WISP = ResourceLocation.fromNamespaceAndPath("irons_spellbooks", "wisp");

    private static List<StableSampler.Candidate> pool(int guidingWeight) {
        return List.of(
                new StableSampler.Candidate(SUNBEAM, 1, 2, LoadoutEntry.Role.ATTACK, false, "UNCOMMON"),
                new StableSampler.Candidate(GUIDING, 1, guidingWeight, LoadoutEntry.Role.ATTACK, false, "COMMON"),
                new StableSampler.Candidate(HEAL, 1, 3, LoadoutEntry.Role.SUPPORT, true, "UNCOMMON"),
                new StableSampler.Candidate(WISP, 1, 2, LoadoutEntry.Role.ATTACK, false, "COMMON"),
                new StableSampler.Candidate(BLESSING, 1, 3, LoadoutEntry.Role.SUPPORT, true, "COMMON")
        );
    }

    @Test
    void samplingIsCompletelyDeterministicAcrossOneHundredCalls() {
        long seed = StableSampler.initialActorSeed(UUID.fromString("11111111-2222-3333-4444-555555555555"), 42L);
        StableSampler.SampleResult first = StableSampler.sample(pool(3), 3, List.of(), seed, HOLY, CLERIC, false, null);
        for (int i = 0; i < 100; i++) {
            StableSampler.SampleResult again = StableSampler.sample(pool(3), 3, List.of(), seed, HOLY, CLERIC, false, null);
            assertEquals(first.basePicks(), again.basePicks());
            assertEquals(first.effectivePicks(), again.effectivePicks());
        }
    }

    @Test
    void changingWeightsPreservesSavedPicks() {
        long seed = StableSampler.initialActorSeed(UUID.randomUUID(), 99L);
        List<ResourceLocation> saved = List.of(GUIDING, SUNBEAM, WISP);
        StableSampler.SampleResult res = StableSampler.sample(pool(100), 3, saved, seed, HOLY, CLERIC, false, null);
        assertEquals(saved, res.basePicks().stream().map(StableSampler.Candidate::canonicalId).toList());
    }

    @Test
    void blacklistingOnePickRetainsValidOnesAndRefillsVacancy() {
        long seed = StableSampler.initialActorSeed(UUID.randomUUID(), 123L);
        List<ResourceLocation> saved = List.of(GUIDING, SUNBEAM, WISP);
        // Remove SUNBEAM (blacklisted) from pool
        List<StableSampler.Candidate> reduced = pool(3).stream()
                .filter(c -> !c.canonicalId().equals(SUNBEAM)).toList();
        StableSampler.SampleResult res = StableSampler.sample(reduced, 3, saved, seed, HOLY, CLERIC, false, null);
        List<ResourceLocation> ids = res.basePicks().stream().map(StableSampler.Candidate::canonicalId).toList();
        assertEquals(3, ids.size());
        assertEquals(GUIDING, ids.get(0));
        assertEquals(WISP, ids.get(1));
        assertFalse(ids.contains(SUNBEAM));
    }

    @Test
    void lessonSubstitutionNeverDisplacesSoleUsableSupportOfNonAttacker() {
        long seed = StableSampler.initialActorSeed(UUID.randomUUID(), 777L);
        // Pool has 1 support (HEAL) and 2 attacks (GUIDING, SUNBEAM); want 2 slots for non-attacker
        List<StableSampler.Candidate> smallPool = List.of(
                new StableSampler.Candidate(HEAL, 1, 1, LoadoutEntry.Role.SUPPORT, true, "UNCOMMON"),
                new StableSampler.Candidate(GUIDING, 1, 5, LoadoutEntry.Role.ATTACK, false, "COMMON"),
                new StableSampler.Candidate(SUNBEAM, 1, 5, LoadoutEntry.Role.ATTACK, false, "COMMON")
        );
        // Saved base has SUNBEAM + HEAL; active lesson requests GUIDING (attack)
        StableSampler.SampleResult res = StableSampler.sample(
                smallPool, 2, List.of(SUNBEAM, HEAL), seed, HOLY, CLERIC, true, GUIDING);
        // Base picks stay untouched
        assertEquals(List.of(SUNBEAM, HEAL), res.basePicks().stream().map(StableSampler.Candidate::canonicalId).toList());
        // Effective picks keep HEAL (sole support) and substitute SUNBEAM -> GUIDING
        List<ResourceLocation> eff = res.effectivePicks().stream().map(StableSampler.Candidate::canonicalId).toList();
        assertTrue(eff.contains(HEAL), "sole usable support of non-attacker must never be displaced");
        assertTrue(eff.contains(GUIDING), "lesson spell should occupy non-support slot");
    }

    @Test
    void rerollRotationChangesSeedDeterministically() {
        long s0 = StableSampler.initialActorSeed(UUID.randomUUID(), 1L);
        long s1 = StableSampler.rotateForReroll(s0, 0);
        long s2 = StableSampler.rotateForReroll(s1, 1);
        assertNotEquals(s0, s1);
        assertNotEquals(s1, s2);
    }
}
