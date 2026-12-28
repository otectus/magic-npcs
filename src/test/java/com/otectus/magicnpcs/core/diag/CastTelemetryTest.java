package com.otectus.magicnpcs.core.diag;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class CastTelemetryTest {

    @AfterEach
    void tearDown() {
        CastTelemetry.reset();
    }

    @Test
    void countersTrackEventsWithoutTraceEnabled() {
        CastTelemetry.reset();
        assertFalse(CastTelemetry.isTraceEnabled());
        CastTelemetry.recordAttempt();
        CastTelemetry.recordAccept(10L, UUID.randomUUID(), "minecraft:skeleton",
                "irons_spellbooks:magic_missile", "pack:test", "ATTACK", "minecraft:zombie",
                "AI", 40, 80, 90L, 10, 6, 0, -10.0F, 1, 1);
        CastTelemetry.recordRefuse(11L, null, null, null, null, null, null, null, "ON_COOLDOWN", 0, 1);
        CastTelemetry.recordLineOfFireScan(false);
        CastTelemetry.recordLineOfFireScan(true);
        CastTelemetry.recordEconomySnapshot(false);
        CastTelemetry.recordEconomySnapshot(true);

        CastTelemetry.CounterSnapshot snap = CastTelemetry.snapshot();
        assertEquals(1L, snap.attempts());
        assertEquals(1L, snap.accepted());
        assertEquals(1L, snap.refused());
        assertEquals(2L, snap.lineOfFireScans());
        assertEquals(1L, snap.lineOfFireOverflows());
        assertEquals(2L, snap.economySnapshots());
        assertEquals(1L, snap.economyDirtyWrites());
        assertEquals(1L, CastTelemetry.refuseCountsByReason().get("ON_COOLDOWN"));
        assertTrue(CastTelemetry.recentTraces(10).isEmpty(), "trace ring must stay empty while trace is off");
    }

    @Test
    void traceRingAndCadenceTrackIntervalsBoundedly() {
        CastTelemetry.reset();
        CastTelemetry.setTraceEnabled(true);
        UUID caster = UUID.randomUUID();
        for (int i = 0; i < 600; i++) {
            CastTelemetry.recordAccept(100L + i * 20L, caster, "twilightforest:death_tome",
                    (i % 2 == 0) ? "irons_spellbooks:magic_missile" : "eclipse_arcana:void_bolt",
                    "pack:tome", "ATTACK", "minecraft:zombie", "AI",
                    40, 80, 180L + i * 20L, 10, 6, 0, -10.0F, 1, 1);
        }
        assertEquals(CastTelemetry.MAX_TRACE_EVENTS, CastTelemetry.recentTraces(1000).size(),
                "trace ring buffer must remain strictly bounded");
        CastTelemetry.CadenceStats agg = CastTelemetry.casterCadence(caster);
        assertEquals(600, agg.casts());
        assertEquals(20L, agg.minIntervalTicks());
        assertEquals(20.0, agg.meanIntervalTicks(), 0.01);

        var perSpell = CastTelemetry.perSpellCadence(caster);
        assertEquals(40L, perSpell.get("irons_spellbooks:magic_missile").minIntervalTicks());
        assertEquals(40L, perSpell.get("eclipse_arcana:void_bolt").minIntervalTicks());
    }

    @Test
    void msptSamplerComputesPercentilesAndResetsCleanly() {
        CastTelemetry.reset();
        CastTelemetry.setTraceEnabled(true);
        for (int i = 0; i < 20; i++) {
            CastTelemetry.onServerTickStart();
            CastTelemetry.onServerTickEnd();
        }
        CastTelemetry.MsptStats stats = CastTelemetry.msptStats();
        assertEquals(20, stats.samples());
        assertTrue(stats.maxMs() >= stats.p99Ms() && stats.p99Ms() >= stats.p95Ms()
                && stats.p95Ms() >= stats.p50Ms() && stats.p50Ms() >= 0.0);

        CastTelemetry.reset();
        assertEquals(0, CastTelemetry.msptStats().samples());
        assertFalse(CastTelemetry.isTraceEnabled());
    }
}
