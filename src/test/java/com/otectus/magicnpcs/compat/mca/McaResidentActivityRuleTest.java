package com.otectus.magicnpcs.compat.mca;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies the SE-011 / XM-007 mutual activity-yield contract in {@link McaResidentView}:
 * training and calm support yield while a resident is in an MCA: Activities session, whereas
 * emergency combat defense and fire self-extinguish are never blocked.
 */
class McaResidentActivityRuleTest {

    @Test
    void inactiveResidentNeverYields() {
        assertFalse(McaResidentView.shouldYieldToActivity(false, true, false, false));
        assertFalse(McaResidentView.shouldYieldToActivity(false, false, false, false));
        assertFalse(McaResidentView.shouldYieldToActivity(false, false, true, false));
        assertFalse(McaResidentView.shouldYieldToActivity(false, false, false, true));
    }

    @Test
    void activeActivityYieldsForTrainingAndCalmSupportOnly() {
        assertTrue(McaResidentView.shouldYieldToActivity(true, true, false, false),
                "training must yield while resident is in an active MCA: Activities session");
        assertTrue(McaResidentView.shouldYieldToActivity(true, false, false, false),
                "calm support must yield while resident is in an active MCA: Activities session");
    }

    @Test
    void activeActivityNeverBlocksEmergencyCombatOrSelfExtinguish() {
        assertFalse(McaResidentView.shouldYieldToActivity(true, false, true, false),
                "emergency combat defense must NOT be blocked by an active activity");
        assertFalse(McaResidentView.shouldYieldToActivity(true, false, false, true),
                "emergency fire self-extinguish must NOT be blocked by an active activity");
    }
}
