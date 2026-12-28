package com.otectus.magicnpcs.core.spell;

import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure JVM tests for Phase C (F-03): verified built-in add-on spell manifests and exact 5-tier
 * provenance precedence.
 */
class BuiltinAddonManifestsTest {

    private static final Function<ResourceLocation, SpellCapability> BUILTIN = id ->
            "irons_spellbooks".equals(id.getNamespace())
                    ? SpellCapability.UNVERIFIED
                    : BuiltinAddonManifests.capabilityOf(id);

    @Test
    void shipsVerifiedCoverageForReportedAddons() {
        assertTrue(BuiltinAddonManifests.addonCount() >= 8,
                "expected at least the 8 priority audited add-ons");
        assertTrue(BuiltinAddonManifests.spellCount() >= 300,
                "expected verified add-on rows loaded, got " + BuiltinAddonManifests.spellCount());

        for (String idStr : new String[]{
                "iss_elden_ring:swift_glintstone_shard",
                "aether_spellbooks:zephyr_blast",
                "dnmmod:chromatic_orb",
                "eclipse_arcana:void_bolt",
                "gtbcs_geomancy_plus:dripstone_bolt",
                "somakespells:water_spear",
                "iss_magicfromtheeast:soul_catalyst",
                "xzcnox_spell_extension:arcane_barrage"
        }) {
            ResourceLocation id = ResourceLocation.parse(idStr);
            SpellCapability cap = BuiltinAddonManifests.capabilityOf(id);
            assertNotNull(cap, "expected verified capability for " + id);
            assertTrue(cap.supported(), "expected supported capability for " + id + ", got " + cap);
            assertNotNull(BuiltinAddonManifests.verifiedAgainst(id));
        }
    }

    @Test
    void verifiedUnsafeAddonSpellsStayRefusedEvenUnderNamespaceTrust() {
        ResourceLocation playerOnly = ResourceLocation.fromNamespaceAndPath("aether_spellbooks", "cloud_sentinels");
        SpellSupportResolver.Verdict v = SpellSupportResolver.resolve(
                playerOnly, BUILTIN, Map.of(), Map.of(), Set.of("aether_spellbooks"));
        assertEquals(SpellCapability.PLAYER_ONLY, v.capability());
        assertEquals(SpellSupportResolver.Provenance.VERIFIED, v.provenance());
        assertFalse(v.capability().supported());
    }

    @Test
    void unlistedAddonSpellsStayUnverifiedByDefaultAndFallThroughToTrust() {
        ResourceLocation unlisted = ResourceLocation.fromNamespaceAndPath("xzcnox_spell_extension", "spectral_arrow");
        assertNull(BuiltinAddonManifests.capabilityOf(unlisted),
                "absent/unverified spell must not be claimed by built-in add-on table");

        SpellSupportResolver.Verdict def = SpellSupportResolver.resolve(
                unlisted, BUILTIN, Map.of(), Map.of(), Set.of());
        assertEquals(SpellCapability.UNVERIFIED, def.capability());
        assertEquals(SpellSupportResolver.Provenance.UNVERIFIED, def.provenance());

        SpellSupportResolver.Verdict trusted = SpellSupportResolver.resolve(
                unlisted, BUILTIN, Map.of(), Map.of(), Set.of("xzcnox_spell_extension"));
        assertEquals(SpellCapability.ADDON_DEFAULT, trusted.capability());
        assertEquals(SpellSupportResolver.Provenance.NAMESPACE_TRUSTED, trusted.provenance());
    }

    @Test
    void datapackManifestAndConfigOverrideOutrankBuiltinAddonManifests() {
        ResourceLocation spell = ResourceLocation.fromNamespaceAndPath("iss_elden_ring", "swift_glintstone_shard");
        SpellSupportResolver.ManifestEntry dp = new SpellSupportResolver.ManifestEntry(
                SpellCapability.PLAYER_ONLY, ResourceLocation.fromNamespaceAndPath("mypack", "override"), "pack override");

        SpellSupportResolver.Verdict vManifest = SpellSupportResolver.resolve(
                spell, BUILTIN, Map.of(spell, dp), Map.of(), Set.of());
        assertEquals(SpellCapability.PLAYER_ONLY, vManifest.capability());
        assertEquals(SpellSupportResolver.Provenance.MANIFEST, vManifest.provenance());

        SpellSupportResolver.Verdict vOverride = SpellSupportResolver.resolve(
                spell, BUILTIN, Map.of(spell, dp), Map.of(spell, SpellCapability.TARGET_ENTITY), Set.of());
        assertEquals(SpellCapability.TARGET_ENTITY, vOverride.capability());
        assertEquals(SpellSupportResolver.Provenance.OVERRIDE, vOverride.provenance());
    }
}
