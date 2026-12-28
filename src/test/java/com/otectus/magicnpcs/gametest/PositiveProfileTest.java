package com.otectus.magicnpcs.gametest;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * REG-35: the harness's own honesty rule (roadmap MN-015).
 *
 * <p>Three cases, and the distinction between the middle two is the whole finding. Through 0.9.0 a
 * missing host and a present one produced the same green result, so a report saying "all integration
 * tests passed" was compatible with no integration test having run. A required host that is absent now
 * has to be a failure; an unrequired one is still a skip, because the offline boot run genuinely does
 * prove something and must stay green.
 */
class PositiveProfileTest {

    private static final String IRONS = "irons_spellbooks";
    private static final String CUSTOMNPCS = "customnpcs";

    /** A present host always runs, profile or no profile. */
    @Test
    void aPresentHostAlwaysRuns() {
        assertEquals(PositiveProfile.Verdict.RUN,
                PositiveProfile.verdictFor(IRONS, true, Set.of()));
        assertEquals(PositiveProfile.Verdict.RUN,
                PositiveProfile.verdictFor(IRONS, true, Set.of(IRONS)));
    }

    /** No profile selected: an absent host is the offline smoke run, and skipping is correct. */
    @Test
    void anAbsentHostSkipsWhenNoProfileRequiresIt() {
        assertEquals(PositiveProfile.Verdict.SKIP,
                PositiveProfile.verdictFor(IRONS, false, Set.of()));
    }

    /** The MN-015 case: a profile that requires the host must fail when it is not there. */
    @Test
    void anAbsentRequiredHostFailsRatherThanSkipping() {
        assertEquals(PositiveProfile.Verdict.MISSING_REQUIRED,
                PositiveProfile.verdictFor(IRONS, false, Set.of(IRONS)));
        assertEquals(PositiveProfile.Verdict.MISSING_REQUIRED,
                PositiveProfile.verdictFor(CUSTOMNPCS, false, Set.of(IRONS, CUSTOMNPCS)));
    }

    /**
     * A profile only makes the hosts it names binding. Under {@code irons-floor} an absent CustomNPCs
     * is still a skip — claiming otherwise would fail tests the selected profile never promised.
     */
    @Test
    void aProfileOnlyBindsTheHostsItNames() {
        assertEquals(PositiveProfile.Verdict.SKIP,
                PositiveProfile.verdictFor(CUSTOMNPCS, false, Set.of(IRONS)));
    }

    /** A null required-set behaves as "nothing is required" rather than throwing. */
    @Test
    void aMissingRequiredSetIsTreatedAsNoProfile() {
        assertEquals(PositiveProfile.Verdict.SKIP,
                PositiveProfile.verdictFor(IRONS, false, null));
    }

    /** A19 / Q01: a loaded host whose version disagrees with the profile pin must fail. */
    @Test
    void versionMismatchFailsEvenWhenHostIsPresent() {
        assertEquals(PositiveProfile.Verdict.VERSION_MISMATCH,
                PositiveProfile.verdictFor(IRONS, true, "1.20.1-3.16.4", Set.of(IRONS),
                        java.util.Map.of(IRONS, "1.20.1-3.15.0"), Set.of()));
        assertEquals(PositiveProfile.Verdict.RUN,
                PositiveProfile.verdictFor(IRONS, true, "1.20.1-3.15.0", Set.of(IRONS),
                        java.util.Map.of(IRONS, "1.20.1-3.15.0"), Set.of()));
    }

    /** Q01/Q02: a forbidden mod loaded in a standalone profile (e.g. field-only) must fail. */
    @Test
    void forbiddenLoadedModFailsProfile() {
        assertEquals(PositiveProfile.Verdict.FORBIDDEN_LOADED,
                PositiveProfile.verdictFor("mca", true, "7.7.6+1.20.1", Set.of("mca"),
                        java.util.Map.of("mca", "7.7.6+1.20.1"), Set.of("irons_spellbooks=1.20.1-3.16.4")));
    }

    @Test
    void parseExpectedVersionsHandlesMultiplePins() {
        var pins = PositiveProfile.parseExpectedVersions("irons_spellbooks=1.20.1-3.15.0, mca=7.7.6+1.20.1");
        assertEquals("1.20.1-3.15.0", pins.get("irons_spellbooks"));
        assertEquals("7.7.6+1.20.1", pins.get("mca"));
    }

    /** MN-AUD-012: multi-mod requireAll/verdictForAll evaluates all required hosts atomically. */
    @Test
    void verdictForAllEvaluatesMultipleHostsAtomically() {
        java.util.List<String> both = java.util.List.of(IRONS, CUSTOMNPCS);
        // Under irons-floor (only IRONS required), present IRONS + absent CUSTOMNPCS must be a single SKIP, not RUN.
        assertEquals(PositiveProfile.Verdict.SKIP,
                PositiveProfile.verdictForAll(both, IRONS::equals, id -> "1.20.1-3.15.0",
                        Set.of(IRONS), java.util.Map.of(IRONS, "1.20.1-3.15.0"), Set.of()));
        // Under irons-customnpcs (both required), absent CUSTOMNPCS must be MISSING_REQUIRED.
        assertEquals(PositiveProfile.Verdict.MISSING_REQUIRED,
                PositiveProfile.verdictForAll(both, IRONS::equals, id -> "1.20.1-3.16.4",
                        Set.of(IRONS, CUSTOMNPCS), java.util.Map.of(), Set.of()));
        // When both hosts are loaded, verdictForAll returns RUN.
        assertEquals(PositiveProfile.Verdict.RUN,
                PositiveProfile.verdictForAll(both, id -> true, id -> "1.0",
                        Set.of(IRONS, CUSTOMNPCS), java.util.Map.of(), Set.of()));
    }
}
