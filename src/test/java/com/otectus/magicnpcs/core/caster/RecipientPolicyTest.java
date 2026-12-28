package com.otectus.magicnpcs.core.caster;

import com.otectus.magicnpcs.core.loadout.LoadoutEntry;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies the reviewed support-spell recipient policy table (§7 R05) covers all 18 Iron's support
 * IDs, distinguishes self-only / ally-only / self-or-explicit-ally / area / hazard classes, and
 * never turns a rejected support ID into an attack.
 */
class RecipientPolicyTest {

    @Test
    void reviewedTableContainsAllEighteenSupportIds() {
        assertEquals(18, RecipientPolicy.reviewedTable().size(),
                "Spec §7 R05 defines exactly 18 reviewed Iron's support spell IDs");
    }

    @Test
    void nativeSelfSpellsRejectExplicitAllyAndAllowSelf() {
        for (String path : new String[]{
                "heal", "greater_heal", "oakskin", "evasion",
                "invisibility", "spider_aspect", "angel_wing", "heartstop"}) {
            ResourceLocation id = ResourceLocation.fromNamespaceAndPath("irons_spellbooks", path);
            assertEquals(RecipientPolicy.Classification.NATIVE_SELF, RecipientPolicy.ruleFor(id).classification());
            assertEquals(CastIntent.SELF, RecipientPolicy.resolveIntent(id, LoadoutEntry.Role.SUPPORT, null));
            assertEquals(CastIntent.SELF, RecipientPolicy.resolveIntent(id, LoadoutEntry.Role.SUPPORT, CastIntent.SELF));
            assertNull(RecipientPolicy.resolveIntent(id, LoadoutEntry.Role.SUPPORT, CastIntent.ALLY));
            assertNull(RecipientPolicy.resolveIntent(id, LoadoutEntry.Role.SUPPORT, CastIntent.ATTACK));
            assertTrue(RecipientPolicy.allowedInGeneratedSupport(id));
        }
    }

    @Test
    void blessingOfLifeIsStrictlyAllyOnly() {
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath("irons_spellbooks", "blessing_of_life");
        assertEquals(RecipientPolicy.Classification.ALLY_ENTITY, RecipientPolicy.ruleFor(id).classification());
        assertEquals(CastIntent.ALLY, RecipientPolicy.resolveIntent(id, LoadoutEntry.Role.SUPPORT, null));
        assertEquals(CastIntent.ALLY, RecipientPolicy.resolveIntent(id, LoadoutEntry.Role.SUPPORT, CastIntent.ALLY));
        assertNull(RecipientPolicy.resolveIntent(id, LoadoutEntry.Role.SUPPORT, CastIntent.SELF));
        assertTrue(RecipientPolicy.isAllyEntityHeal(id));
    }

    @Test
    void hasteDefaultsToSelfAndAllowsExplicitAlly() {
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath("irons_spellbooks", "haste");
        assertEquals(RecipientPolicy.Classification.SELF_OR_EXPLICIT_ALLY, RecipientPolicy.ruleFor(id).classification());
        assertEquals(CastIntent.SELF, RecipientPolicy.resolveIntent(id, LoadoutEntry.Role.SUPPORT, null));
        assertEquals(CastIntent.SELF, RecipientPolicy.resolveIntent(id, LoadoutEntry.Role.SUPPORT, CastIntent.SELF));
        assertEquals(CastIntent.ALLY, RecipientPolicy.resolveIntent(id, LoadoutEntry.Role.SUPPORT, CastIntent.ALLY));
    }

    @Test
    void areaAndHazardSpellsFollowSafeBounds() {
        ResourceLocation hc = ResourceLocation.fromNamespaceAndPath("irons_spellbooks", "healing_circle");
        assertEquals(RecipientPolicy.Classification.ALLY_AREA_FIELD, RecipientPolicy.ruleFor(hc).classification());
        assertFalse(RecipientPolicy.allowedInGeneratedSupport(hc));
        assertEquals(CastIntent.ALLY, RecipientPolicy.resolveIntent(hc, LoadoutEntry.Role.SUPPORT, null));

        for (String path : new String[]{"cleanse", "fortify", "cloud_of_regeneration"}) {
            ResourceLocation id = ResourceLocation.fromNamespaceAndPath("irons_spellbooks", path);
            assertEquals(RecipientPolicy.Classification.SELF_AREA_FIELD, RecipientPolicy.ruleFor(id).classification());
            assertFalse(RecipientPolicy.allowedInGeneratedSupport(id));
            assertEquals(CastIntent.SELF_AREA, RecipientPolicy.resolveIntent(id, LoadoutEntry.Role.SUPPORT, null));
        }

        for (String path : new String[]{"shield", "fang_ward", "ice_block", "frost_step"}) {
            ResourceLocation id = ResourceLocation.fromNamespaceAndPath("irons_spellbooks", path);
            assertTrue(RecipientPolicy.isHazardExcluded(id));
            assertFalse(RecipientPolicy.allowedInGeneratedSupport(id));
            assertNull(RecipientPolicy.resolveIntent(id, LoadoutEntry.Role.SUPPORT, null));
        }
    }

    @Test
    void unreviewedSupportIdRequiresExplicitRecipientAndNeverTurnsIntoAttack() {
        ResourceLocation unknown = ResourceLocation.fromNamespaceAndPath("some_addon", "mystery_buff");
        assertEquals(RecipientPolicy.Classification.UNREVIEWED, RecipientPolicy.ruleFor(unknown).classification());
        assertNull(RecipientPolicy.resolveIntent(unknown, LoadoutEntry.Role.SUPPORT, null));
        assertNull(RecipientPolicy.resolveIntent(unknown, LoadoutEntry.Role.SUPPORT, CastIntent.ATTACK));
        assertEquals(CastIntent.SELF, RecipientPolicy.resolveIntent(unknown, LoadoutEntry.Role.SUPPORT, CastIntent.SELF));
    }

    @Test
    void effectFamilyDistinguishesAllyBuffFromAllyHeal() {
        assertEquals(ActionLease.EffectFamily.BUFF,
                RecipientPolicy.effectFamilyFor(ResourceLocation.fromNamespaceAndPath("irons_spellbooks", "haste"), CastIntent.ALLY));
        assertEquals(ActionLease.EffectFamily.HEAL,
                RecipientPolicy.effectFamilyFor(ResourceLocation.fromNamespaceAndPath("irons_spellbooks", "blessing_of_life"), CastIntent.ALLY));
        assertEquals(ActionLease.EffectFamily.HEAL,
                RecipientPolicy.effectFamilyFor(ResourceLocation.fromNamespaceAndPath("irons_spellbooks", "healing_circle"), CastIntent.ALLY));
        assertNull(RecipientPolicy.effectFamilyFor(ResourceLocation.fromNamespaceAndPath("irons_spellbooks", "heal"), CastIntent.SELF));
        assertNull(RecipientPolicy.effectFamilyFor(ResourceLocation.fromNamespaceAndPath("irons_spellbooks", "firebolt"), CastIntent.ATTACK));
    }
}
