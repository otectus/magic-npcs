package com.otectus.magicnpcs.core.training;

import com.google.gson.JsonParser;
import com.otectus.magicnpcs.core.assignment.HostPolicyHooks.KingdomsHook.SettlementAuthority;
import com.otectus.magicnpcs.core.loadout.LoadoutParser;
import com.otectus.magicnpcs.core.loadout.LoadoutRecord;
import com.otectus.magicnpcs.core.loadout.LoadoutSourceTier;
import com.otectus.magicnpcs.core.loadout.RegistryChecks;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure JVM tests for Phase D: MCA: Kingdoms settlement mage commissioning authority policy, school
 * eligibility rules, and the balanced {@code 12_runecraft_roles} datapack sample.
 */
class KingdomsCommissionServiceTest {

    private static final UUID SETTLEMENT_ID = UUID.fromString("11111111-2222-3333-4444-555555555555");
    private static final RegistryChecks ALL_PRESENT =
            RegistryChecks.of(id -> true, id -> true, id -> true, ns -> true);

    @Test
    void evaluateAuthorityHonorsUnavailableNoSettlementModesAndRoles() {
        assertEquals(KingdomsCommissionService.Status.DISABLED_OR_UNAVAILABLE,
                KingdomsCommissionService.evaluateAuthority(SettlementAuthority.UNAVAILABLE, "MILITARY_SITES", List.of()));
        assertEquals(KingdomsCommissionService.Status.NO_SETTLEMENT,
                KingdomsCommissionService.evaluateAuthority(SettlementAuthority.NO_SETTLEMENT, "MILITARY_SITES", List.of()));

        SettlementAuthority localOnly = new SettlementAuthority(
                true, true, SETTLEMENT_ID, "Oakford", "MAYOR", true, false, false);
        assertEquals(KingdomsCommissionService.Status.AUTHORITY_DENIED,
                KingdomsCommissionService.evaluateAuthority(localOnly, "MILITARY_SITES", List.of()));
        assertEquals(KingdomsCommissionService.Status.SUCCESS,
                KingdomsCommissionService.evaluateAuthority(localOnly, "LOCAL", List.of()));
        assertEquals(KingdomsCommissionService.Status.AUTHORITY_DENIED,
                KingdomsCommissionService.evaluateAuthority(localOnly, "REALM", List.of()));

        SettlementAuthority marshal = new SettlementAuthority(
                true, true, SETTLEMENT_ID, "Oakford", "MARSHAL", true, true, true);
        assertEquals(KingdomsCommissionService.Status.SUCCESS,
                KingdomsCommissionService.evaluateAuthority(marshal, "MILITARY_SITES", List.of("MONARCH", "MARSHAL")));
        assertEquals(KingdomsCommissionService.Status.ROLE_DENIED,
                KingdomsCommissionService.evaluateAuthority(marshal, "MILITARY_SITES", List.of("MONARCH")));
    }

    @Test
    void schoolAllowlistGatesCommissioningCleanly() {
        ResourceLocation fire = ResourceLocation.fromNamespaceAndPath("irons_spellbooks", "fire");
        ResourceLocation eldritch = ResourceLocation.fromNamespaceAndPath("irons_spellbooks", "eldritch");
        assertTrue(KingdomsCommissionService.isSchoolAllowed(fire, List.of(fire)));
        assertFalse(KingdomsCommissionService.isSchoolAllowed(eldritch, List.of(fire)));
        assertFalse(KingdomsCommissionService.isSchoolAllowed(null, List.of(fire)));
    }

    @Test
    void runecraftRolesSampleLoadoutsParseCleanly() throws Exception {
        Path dir = Path.of("datapack_samples/12_runecraft_roles/data/runecraft_roles/spellcasters");
        assertTrue(Files.isDirectory(dir), "expected 12_runecraft_roles directory");
        String[] files = {
                "recruit_battlemage.json",
                "mca_warden_pyromancer.json",
                "mca_sentry_cryomancer.json",
                "frontier_hedge_mage.json"
        };
        for (String name : files) {
            Path p = dir.resolve(name);
            assertTrue(Files.exists(p), "missing sample " + p);
            LoadoutRecord rec = LoadoutParser.parse(
                    ResourceLocation.fromNamespaceAndPath("runecraft_roles", name.replace(".json", "")),
                    JsonParser.parseString(Files.readString(p)),
                    "12_runecraft_roles",
                    LoadoutSourceTier.DATAPACK,
                    false, null, null, ALL_PRESENT);
            assertEquals(LoadoutRecord.Status.ACTIVE, rec.status(),
                    name + " must parse ACTIVE: " + rec.problems());
            assertFalse(rec.hasErrors(), name + " had errors: " + rec.problems());
            assertTrue(rec.loadout().allowTraining(), name + " should keep allow_training=true");
            assertTrue(rec.loadout().globalCastCooldownTicks() != null && rec.loadout().globalCastCooldownTicks() > 0,
                    name + " should specify balanced global_cast_cooldown");
        }
    }
}
