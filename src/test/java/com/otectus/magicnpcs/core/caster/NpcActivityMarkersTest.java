package com.otectus.magicnpcs.core.caster;

import net.minecraft.nbt.CompoundTag;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies SE-011 / XM-007 lightweight PersistentData activity markers ({@code magicnpcs:busy},
 * {@code magicnpcs:casting}, {@code mcaactivities:active}) and {@link ActionLease} lifecycle
 * observer notifications without allocating {@code ForgeData} on untouched entities.
 */
class NpcActivityMarkersTest {

    @Test
    void readingAndClearingUntouchedTagWritesNothing() {
        CompoundTag tag = new CompoundTag();
        assertFalse(NpcActivityMarkers.isBusy(tag));
        assertFalse(NpcActivityMarkers.isCasting(tag));
        assertFalse(NpcActivityMarkers.isInMcaActivity(tag));
        NpcActivityMarkers.setBusy(tag, false);
        NpcActivityMarkers.setCasting(tag, false);
        NpcActivityMarkers.clearAll(tag);
        assertTrue(tag.isEmpty(), "read/clear on an untouched tag must never allocate keys");
    }

    @Test
    void busyAndCastingMarkersSetAndClearWithoutTouchingForeignActivityMarker() {
        CompoundTag tag = new CompoundTag();
        tag.putBoolean(NpcActivityMarkers.KEY_MCA_ACTIVITIES_ACTIVE, true);
        assertTrue(NpcActivityMarkers.isInMcaActivity(tag));

        NpcActivityMarkers.setBusy(tag, true);
        NpcActivityMarkers.setCasting(tag, true);
        assertTrue(NpcActivityMarkers.isBusy(tag));
        assertTrue(NpcActivityMarkers.isCasting(tag));
        assertTrue(tag.getBoolean("magicnpcs:busy"));
        assertTrue(tag.getBoolean("magicnpcs:casting"));

        NpcActivityMarkers.clearAll(tag);
        assertFalse(NpcActivityMarkers.isBusy(tag));
        assertFalse(NpcActivityMarkers.isCasting(tag));
        assertFalse(tag.contains("magicnpcs:busy"));
        assertFalse(tag.contains("magicnpcs:casting"));
        assertTrue(NpcActivityMarkers.isInMcaActivity(tag),
                "clearing MagicNPCs markers must never remove mcaactivities:active");
    }

    @Test
    void actionLeaseListenerFiresOnAcquireReleaseExpireAndClear() {
        ActionLease leases = new ActionLease();
        List<String> events = new ArrayList<>();
        leases.setListener(new ActionLease.LeaseListener() {
            @Override
            public void onLeaseAcquired(ActionLease.Token token) {
                events.add("acquire:" + token.kind());
            }

            @Override
            public void onLeaseReleased(ActionLease.Token token) {
                // Map must already reflect release before the listener inspects isBusy().
                assertFalse(leases.isBusy(token.actorUuid(), token.acquiredAt()),
                        "lease must already be removed before onLeaseReleased fires");
                events.add("release:" + token.kind());
            }
        });

        UUID actor = UUID.randomUUID();
        ActionLease.Token cast = leases.tryAcquire(actor, ActionLease.OwnerKind.AI_CAST, 100L, 40L, null, null);
        assertNotNull(cast);
        leases.release(cast);

        ActionLease.Token care = leases.tryAcquire(actor, ActionLease.OwnerKind.FIELD_CARE, 110L, 20L, null, null);
        assertNotNull(care);
        leases.expireStale(150L);

        ActionLease.Token teach = leases.tryAcquire(actor, ActionLease.OwnerKind.INSTRUCTION_TEACHER, 160L, 40L, null, null);
        assertNotNull(teach);
        leases.clear();

        assertEquals(List.of(
                "acquire:AI_CAST", "release:AI_CAST",
                "acquire:FIELD_CARE", "release:FIELD_CARE",
                "acquire:INSTRUCTION_TEACHER", "release:INSTRUCTION_TEACHER"
        ), events);
    }
}
