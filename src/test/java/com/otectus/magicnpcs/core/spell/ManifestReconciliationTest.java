package com.otectus.magicnpcs.core.spell;

import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The manifest-versus-registry diff: the check that catches a checked-in table drifting away from the
 * Iron's version actually installed.
 */
class ManifestReconciliationTest {

    @Test
    void manifestRowWithNoRegisteredSpellIsUnregistered() {
        ManifestReconciliation.Result result = ManifestReconciliation.diff(
                Set.of("root", "thunder_step"), Set.of("root"));
        assertEquals(List.of("thunder_step"), result.unregistered());
        assertEquals(List.of(), result.unlisted());
        assertEquals(2, result.rows());
    }

    @Test
    void registeredSpellWithNoManifestRowIsUnlisted() {
        ManifestReconciliation.Result result = ManifestReconciliation.diff(
                Set.of("root"), Set.of("root", "tidal_lance", "acupuncture"));
        assertEquals(List.of(), result.unregistered());
        assertEquals(List.of("acupuncture", "tidal_lance"), result.unlisted());
    }

    /** {@code none} is Iron's placeholder, not a spell: it is never counted or reported. */
    @Test
    void placeholderIsExcludedFromBothSides() {
        ManifestReconciliation.Result result = ManifestReconciliation.diff(
                Set.of("none", "root"), Set.of("none", "root"));
        assertEquals(1, result.rows());
        assertEquals(List.of(), result.unregistered());
        assertEquals(List.of(), result.unlisted());
    }

    @Test
    void emptyInputsDiffToNothing() {
        ManifestReconciliation.Result result = ManifestReconciliation.diff(Set.of(), Set.of());
        assertEquals(0, result.rows());
        assertEquals(List.of(), result.unregistered());
        assertEquals(List.of(), result.unlisted());
        assertEquals("manifest: 0 rows, 0 unregistered, 0 unlisted", result.summary());
    }

    @Test
    void summaryNamesBothDirections() {
        ManifestReconciliation.Result result = ManifestReconciliation.diff(
                Set.of("root", "thunder_step"), Set.of("root", "tidal_lance"));
        assertEquals("manifest: 2 rows, 1 unregistered, 1 unlisted", result.summary());
    }

    @Test
    void datapackManifestReconciliationFlagsAbsentSpellsWithoutDroppingPresentOnes() {
        ResourceLocation packFileA = ResourceLocation.fromNamespaceAndPath("magicnpcs", "spell_manifests/addons.json");
        ResourceLocation packFileB = ResourceLocation.fromNamespaceAndPath("magicnpcs", "spell_manifests/custom.json");
        ResourceLocation fireball = ResourceLocation.fromNamespaceAndPath("irons_spellbooks", "fireball");
        ResourceLocation absentOne = ResourceLocation.fromNamespaceAndPath("traveloptics", "phantom_slash");
        ResourceLocation absentTwo = ResourceLocation.fromNamespaceAndPath("removed_addon", "astral_beam");

        Map<ResourceLocation, SpellSupportResolver.ManifestEntry> datapack = new LinkedHashMap<>();
        datapack.put(fireball, new SpellSupportResolver.ManifestEntry(SpellCapability.DIRECT, packFileA, ""));
        datapack.put(absentOne, new SpellSupportResolver.ManifestEntry(SpellCapability.DIRECT, packFileA, ""));
        datapack.put(absentTwo, new SpellSupportResolver.ManifestEntry(SpellCapability.TARGET_ENTITY, packFileB, ""));

        ManifestReconciliation.DatapackResult result = ManifestReconciliation.diffDatapack(
                datapack, Set.of(fireball));

        assertEquals(3, result.totalEntries());
        assertEquals(1, result.registeredCount());
        assertTrue(result.hasAbsent());
        assertEquals(List.of(absentTwo, absentOne), result.absentSpells());
        assertEquals(List.of(absentOne), result.absentBySource().get(packFileA));
        assertEquals(List.of(absentTwo), result.absentBySource().get(packFileB));
        assertEquals("datapack manifests: 3 entries, 2 absent/unregistered (filtered out)", result.summary());
        assertEquals("removed_addon:astral_beam (+1 more)", result.formatAbsentSample(1));
        assertEquals("removed_addon:astral_beam, traveloptics:phantom_slash", result.formatAbsentSample(10));
    }

    @Test
    void datapackManifestReconciliationCleanWhenAllRegisteredOrEmpty() {
        ResourceLocation packFile = ResourceLocation.fromNamespaceAndPath("magicnpcs", "spell_manifests/clean.json");
        ResourceLocation heal = ResourceLocation.fromNamespaceAndPath("irons_spellbooks", "heal");

        ManifestReconciliation.DatapackResult clean = ManifestReconciliation.diffDatapack(
                Map.of(heal, new SpellSupportResolver.ManifestEntry(SpellCapability.DIRECT, packFile, "")),
                Set.of(heal));
        assertFalse(clean.hasAbsent());
        assertEquals("datapack manifests: 1 entries, all registered", clean.summary());

        ManifestReconciliation.DatapackResult empty = ManifestReconciliation.diffDatapack(Map.of(), Set.of(heal));
        assertFalse(empty.hasAbsent());
        assertEquals("datapack manifests: 0 entries", empty.summary());
    }

    @Test
    void spellManifestStoreReloadAdvancesGenerationAndFiresInvalidationHooks() {
        AtomicInteger invalidations = new AtomicInteger();
        Runnable listener = invalidations::incrementAndGet;
        SpellManifestStore.addReloadListener(listener);
        try {
            long beforeGen = SpellManifestStore.generation();
            ResourceLocation file = ResourceLocation.fromNamespaceAndPath("magicnpcs", "spell_manifests/reload_test.json");
            ResourceLocation spell = ResourceLocation.fromNamespaceAndPath("custom_addon", "test_bolt");

            SpellManifestStore.replace(Map.of(
                    spell, new SpellSupportResolver.ManifestEntry(SpellCapability.DIRECT, file, "")));
            long genAfterAdd = SpellManifestStore.generation();
            assertEquals(beforeGen + 1, genAfterAdd);
            assertEquals(1, invalidations.get());
            assertTrue(SpellManifestStore.snapshot().containsKey(spell));

            // Removing the manifest on the next reload immediately clears the store and notifies listeners.
            SpellManifestStore.replace(Map.of());
            assertEquals(genAfterAdd + 1, SpellManifestStore.generation());
            assertEquals(2, invalidations.get());
            assertFalse(SpellManifestStore.snapshot().containsKey(spell));
        } finally {
            SpellManifestStore.removeReloadListener(listener);
            SpellManifestStore.clearForTest();
        }
    }
}
