package com.otectus.magicnpcs.core.assignment;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for R03 / A05: conditional attribute base restoration and foreign-owner conflict detection.
 */
class OwnedChangesTest {

    @Test
    void restoresPriorAttributeBaseOnlyWhenUnchangedByForeignMod() {
        OwnedChanges owned = new OwnedChanges();
        // Original base = 20, Magic NPCs applies 90.
        assertTrue(owned.tryClaimMaxManaWrite(20.0, 90.0));
        owned.recordActualMaxManaBase(90.0);
        // On relinquish with current base still 90 -> restores 20.
        assertEquals(20.0, owned.consumeMaxManaRestoreIfUnchanged(90.0));

        // Second cycle: original base = 20, applies 90, then another mod changes base to 250.
        assertTrue(owned.tryClaimMaxManaWrite(20.0, 90.0));
        owned.recordActualMaxManaBase(90.0);
        assertFalse(owned.tryClaimMaxManaWrite(250.0, 100.0), "foreign modification must suspend writes");
        assertTrue(owned.foreignMaxManaConflict());
        assertNull(owned.consumeMaxManaRestoreIfUnchanged(250.0), "must not clobber foreign owner's value");
    }

    @Test
    void explicitResetClearsForeignConflictForFreshAuthorization() {
        OwnedChanges owned = new OwnedChanges();
        assertTrue(owned.tryClaimMaxManaWrite(20.0, 90.0));
        assertFalse(owned.tryClaimMaxManaWrite(200.0, 100.0));
        assertTrue(owned.foreignMaxManaConflict());

        owned.resetForeignAttributeConflicts();
        assertFalse(owned.foreignMaxManaConflict());
        assertTrue(owned.tryClaimMaxManaWrite(200.0, 120.0));
    }
}
