package com.otectus.magicnpcs.core.caster;

import com.otectus.magicnpcs.core.util.LineOfFire;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies {@link ActionLease} single-actor exclusivity, per-effect-family recipient claims (Q14),
 * stale token expiry, matching-token release safety, and {@link LineOfFire#OVERFLOW_UNSAFE}.
 */
class ActionLeaseTest {

    @Test
    void singleLeasePerActorAndMatchingTokenReleaseOnly() {
        ActionLease leases = new ActionLease();
        UUID actor = UUID.randomUUID();
        ActionLease.Token t1 = leases.tryAcquire(actor, ActionLease.OwnerKind.AI_CAST, 100L, 60L, null, null);
        assertNotNull(t1);
        assertTrue(leases.isBusy(actor, 110L));
        assertTrue(leases.isBusyWith(actor, 110L, ActionLease.OwnerKind.AI_CAST));
        assertFalse(leases.isBusyWith(actor, 110L, ActionLease.OwnerKind.FIELD_CARE));

        // Second acquire on same actor is refused while live.
        assertNull(leases.tryAcquire(actor, ActionLease.OwnerKind.FIELD_CARE, 110L, 60L, null, null));

        // Wrong token cannot release t1.
        ActionLease.Token bogus = new ActionLease.Token(999999L, actor, ActionLease.OwnerKind.FIELD_CARE, 110L, 170L, null, null);
        leases.release(bogus);
        assertTrue(leases.isBusy(actor, 110L));

        // Matching token releases cleanly.
        leases.release(t1);
        assertFalse(leases.isBusy(actor, 110L));
        assertNotNull(leases.tryAcquire(actor, ActionLease.OwnerKind.FIELD_CARE, 115L, 60L, null, null));
    }

    @Test
    void recipientClaimBlocksSecondHealerForSameEffectFamilyOnly() {
        ActionLease leases = new ActionLease();
        UUID helper1 = UUID.randomUUID();
        UUID helper2 = UUID.randomUUID();
        UUID helper3 = UUID.randomUUID();
        UUID patient = UUID.randomUUID();

        ActionLease.Token t1 = leases.tryAcquire(helper1, ActionLease.OwnerKind.FIELD_CARE,
                200L, 40L, patient, ActionLease.EffectFamily.HEAL);
        assertNotNull(t1);
        assertTrue(leases.isRecipientClaimed(patient, ActionLease.EffectFamily.HEAL, 205L));
        assertFalse(leases.isRecipientClaimed(patient, ActionLease.EffectFamily.EXTINGUISH, 205L));

        // Second healer cannot claim same patient for HEAL.
        assertNull(leases.tryAcquire(helper2, ActionLease.OwnerKind.AI_CAST,
                205L, 40L, patient, ActionLease.EffectFamily.HEAL));

        // Extinguisher CAN claim same patient for EXTINGUISH concurrently.
        ActionLease.Token t3 = leases.tryAcquire(helper3, ActionLease.OwnerKind.FIELD_CARE,
                205L, 40L, patient, ActionLease.EffectFamily.EXTINGUISH);
        assertNotNull(t3);

        // After t1 expires, helper2 can claim patient for HEAL.
        ActionLease.Token t2 = leases.tryAcquire(helper2, ActionLease.OwnerKind.AI_CAST,
                250L, 40L, patient, ActionLease.EffectFamily.HEAL);
        assertNotNull(t2);
    }

    @Test
    void lineOfFireOverflowScanAlwaysFailsClosed() {
        assertFalse(LineOfFire.OVERFLOW_UNSAFE.isEmpty());
        assertFalse(LineOfFire.OVERFLOW_UNSAFE.clearAt(0.0D, LineOfFire.Geometry.CORRIDOR));
        assertFalse(LineOfFire.OVERFLOW_UNSAFE.clearAt(1.5D, LineOfFire.Geometry.TARGET_BLAST));
        assertFalse(LineOfFire.OVERFLOW_UNSAFE.clearAt(4.0D, LineOfFire.Geometry.CASTER_AOE));
    }
}
