package com.otectus.magicnpcs.core.assignment;

import com.otectus.magicnpcs.compat.CustomNpcsCompat;
import com.otectus.magicnpcs.core.caster.FrameworkEligibility;
import com.otectus.magicnpcs.core.loadout.LoadoutConditions;
import com.otectus.magicnpcs.core.loadout.LoadoutEntry;
import com.otectus.magicnpcs.core.loadout.LoadoutManager;
import com.otectus.magicnpcs.core.loadout.LoadoutResolution;
import com.otectus.magicnpcs.core.loadout.LoadoutSourceTier;
import com.otectus.magicnpcs.core.loadout.NativeAttackPolicy;
import com.otectus.magicnpcs.core.loadout.SpellcasterLoadout;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for R01 / A01 / Q03 / Q04: hard actor eligibility, MCA opt-out quarantine,
 * trust thresholds, edit locks, positive role scoping, and point-to-AABB reach math.
 */
@SuppressWarnings("deprecation")
class ActorPolicyTest {

    private static final ResourceLocation MCA_MALE = ResourceLocation.fromNamespaceAndPath("mca", "male_villager");
    private static final ResourceLocation MCA_FEMALE = ResourceLocation.fromNamespaceAndPath("mca", "female_villager");
    private static final ResourceLocation VILLAGER = ResourceLocation.fromNamespaceAndPath("minecraft", "villager");
    private static final ResourceLocation RECRUIT = ResourceLocation.fromNamespaceAndPath("recruits", "recruit");
    private static final ResourceLocation GUARD_ROLE = ResourceLocation.fromNamespaceAndPath("magicnpcs", "role/guard");
    private static final ResourceLocation ARCHER_ROLE = ResourceLocation.fromNamespaceAndPath("magicnpcs", "role/archer");
    private static final ResourceLocation HOME_LIB = ResourceLocation.fromNamespaceAndPath("magicnpcs", "home/library");

    @Test
    void hardTypeGateRefusesEmptyBucketWhenDisabledOrCompatOff() {
        LoadoutResolution typeOff = LoadoutManager.checkHardTypeGate(MCA_MALE, true, true, true);
        assertNotNull(typeOff);
        assertEquals(LoadoutResolution.Status.TYPE_DISABLED_BY_CONFIG, typeOff.status());

        LoadoutResolution compatOff = LoadoutManager.checkHardTypeGate(MCA_MALE, false, false, true);
        assertNotNull(compatOff);
        assertEquals(LoadoutResolution.Status.COMPAT_TOGGLE_OFF, compatOff.status());

        assertNull(LoadoutManager.checkHardTypeGate(MCA_MALE, false, true, true));
    }

    @Test
    void hardEligibilityQuarantinesDisabledOrBrokenMcaAndProxiesAndCustody() {
        var mcaDisabled = ActorPolicy.decideHardEligibility(
                MCA_MALE, true, false, false, true, false, false, false,
                FrameworkEligibility.decide("mca", CustomNpcsCompat.Status.ABSENT, true));
        assertFalse(mcaDisabled.allowed());
        assertEquals(ActorPolicy.EligibilityCode.NAMESPACE_DISABLED, mcaDisabled.code());

        var mcaQuarantined = ActorPolicy.decideHardEligibility(
                MCA_FEMALE, true, false, true, false, true, false, false,
                FrameworkEligibility.decide("mca", CustomNpcsCompat.Status.ABSENT, true));
        assertFalse(mcaQuarantined.allowed());
        assertEquals(ActorPolicy.EligibilityCode.MCA_QUARANTINED, mcaQuarantined.code());

        var proxy = ActorPolicy.decideHardEligibility(
                MCA_MALE, true, false, true, true, false, true, false,
                FrameworkEligibility.decide("mca", CustomNpcsCompat.Status.ABSENT, true));
        assertFalse(proxy.allowed());
        assertEquals(ActorPolicy.EligibilityCode.PROXY_QUARANTINED, proxy.code());

        var custody = ActorPolicy.decideHardEligibility(
                VILLAGER, false, false, true, false, false, false, true,
                FrameworkEligibility.decide("minecraft", CustomNpcsCompat.Status.ABSENT, true));
        assertFalse(custody.allowed());
        assertEquals(ActorPolicy.EligibilityCode.CUSTODY_OR_RESTRAINED, custody.code());

        var ok = ActorPolicy.decideHardEligibility(
                MCA_MALE, true, false, true, true, false, false, false,
                FrameworkEligibility.decide("mca", CustomNpcsCompat.Status.ABSENT, true));
        assertTrue(ok.allowed());
    }

    @Test
    void mcaTrustThresholdsEnforceExactSpecBoundaries() {
        // F = 40: ceil(F/2) = 20 for magical learning, 40 for civilian edits, 40 for guard edits even for family.
        assertTrue(ActorPolicy.decideMcaTrust(0, 40, false, false, 0, -10, ActorPolicy.ActionKind.LEARN_PRACTICAL).allowed());
        assertFalse(ActorPolicy.decideMcaTrust(-1, 40, true, false, 0, -10, ActorPolicy.ActionKind.LEARN_PRACTICAL).allowed());

        // Magical learning: 19 denied for stranger, 20 allowed, 0 allowed for immediate family.
        assertFalse(ActorPolicy.decideMcaTrust(19, 40, false, false, 0, -10, ActorPolicy.ActionKind.LEARN_MAGICAL).allowed());
        assertTrue(ActorPolicy.decideMcaTrust(20, 40, false, false, 0, -10, ActorPolicy.ActionKind.LEARN_MAGICAL).allowed());
        assertTrue(ActorPolicy.decideMcaTrust(0, 40, true, false, 0, -10, ActorPolicy.ActionKind.LEARN_MAGICAL).allowed());

        // Civilian edit: 39 denied for stranger, 40 allowed, 0 allowed for immediate family.
        assertFalse(ActorPolicy.decideMcaTrust(39, 40, false, false, 0, -10, ActorPolicy.ActionKind.ASSIGN_SCHOOL).allowed());
        assertTrue(ActorPolicy.decideMcaTrust(40, 40, false, false, 0, -10, ActorPolicy.ActionKind.ASSIGN_SCHOOL).allowed());
        assertTrue(ActorPolicy.decideMcaTrust(0, 40, true, false, 0, -10, ActorPolicy.ActionKind.ASSIGN_SCHOOL).allowed());

        // Guard edit: requires full F=40 EVEN FOR FAMILY (§8 R11).
        assertFalse(ActorPolicy.decideMcaTrust(39, 40, true, true, 0, -10, ActorPolicy.ActionKind.STOP_CASTING).allowed());
        assertTrue(ActorPolicy.decideMcaTrust(40, 40, true, true, 0, -10, ActorPolicy.ActionKind.STOP_CASTING).allowed());

        // Mood < -10 defers teaching/learning, mood == -10 permits.
        assertFalse(ActorPolicy.decideMcaTrust(40, 40, false, false, -11, -10, ActorPolicy.ActionKind.LEARN_MAGICAL).allowed());
        assertTrue(ActorPolicy.decideMcaTrust(40, 40, false, false, -10, -10, ActorPolicy.ActionKind.LEARN_MAGICAL).allowed());
    }

    @Test
    void trainingLockAndFortyTickIntervalEnforceOwnership() {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();

        // Within 40-tick edit interval: even same author and op wait.
        assertFalse(ActorPolicy.decideEditLock(alice, 1020L, alice, 2200L, 1000L, false).allowed());
        assertFalse(ActorPolicy.decideEditLock(alice, 1039L, alice, 2200L, 1000L, true).allowed());

        // After 40 ticks: same author may undo within 1,200t lock; different non-op blocked; op allowed.
        assertTrue(ActorPolicy.decideEditLock(alice, 1040L, alice, 2200L, 1000L, false).allowed());
        assertFalse(ActorPolicy.decideEditLock(bob, 1040L, alice, 2200L, 1000L, false).allowed());
        assertTrue(ActorPolicy.decideEditLock(bob, 1040L, alice, 2200L, 1000L, true).allowed());
        assertTrue(ActorPolicy.decideEditLock(bob, 2200L, alice, 2200L, 1000L, false).allowed());
    }

    @Test
    void positiveRoleScopeAcceptsOnlyPositiveRolePredicates() {
        LoadoutConditions allOfRole = new LoadoutConditions(null, null, null, null, null, null, null, null, null,
                Set.of(GUARD_ROLE, HOME_LIB), Set.of(), Set.of());
        assertTrue(allOfRole.hasPositiveRoleScope());

        LoadoutConditions anyOfOnlyRoles = new LoadoutConditions(null, null, null, null, null, null, null, null, null,
                Set.of(), Set.of(GUARD_ROLE, ARCHER_ROLE), Set.of());
        assertTrue(anyOfOnlyRoles.hasPositiveRoleScope());

        LoadoutConditions anyOfMixed = new LoadoutConditions(null, null, null, null, null, null, null, null, null,
                Set.of(), Set.of(GUARD_ROLE, HOME_LIB), Set.of());
        assertFalse(anyOfMixed.hasPositiveRoleScope(), "mixed any_of with non-role trait cannot grant positive role scope");

        LoadoutConditions noneOfOnly = new LoadoutConditions(null, null, null, null, null, null, null, null, null,
                Set.of(), Set.of(), Set.of(GUARD_ROLE));
        assertFalse(noneOfOnly.hasPositiveRoleScope(), "negative none_of predicate never grants scope");
    }

    @Test
    void allowTrainingDefaultsToTrueOnlyForBuiltInRecruits() {
        LoadoutEntry e = new LoadoutEntry(ResourceLocation.fromNamespaceAndPath("irons_spellbooks", "magic_missile"),
                1, 1, 0, 16, 1.0, LoadoutEntry.Role.ATTACK);
        SpellcasterLoadout builtinRecruit = new SpellcasterLoadout(RECRUIT, null, 80, 8, List.of(e),
                null, null, 1, ResourceLocation.fromNamespaceAndPath("magicnpcs", "recruit"), false, true,
                LoadoutSourceTier.BUILT_IN, null, NativeAttackPolicy.COEXIST, null);
        assertTrue(builtinRecruit.allowTraining());

        // Pack override of the exact same ID has tier DATAPACK -> defaults false (§11 R09).
        SpellcasterLoadout packOverride = new SpellcasterLoadout(RECRUIT, null, 80, 8, List.of(e),
                null, null, 1, ResourceLocation.fromNamespaceAndPath("magicnpcs", "recruit"), false, true,
                LoadoutSourceTier.DATAPACK, null, NativeAttackPolicy.COEXIST, null);
        assertFalse(packOverride.allowTraining());
    }

    @Test
    void pointToAabbDistanceMatchesNearestSurfacePoint() {
        AABB box = new AABB(10, 0, 0, 12, 2, 2);
        // Eye at (5, 1, 1) -> nearest point on box is (10, 1, 1) -> distance 5.0 -> squared 25.0.
        assertEquals(25.0D, ActorPolicy.distanceSqrPointToAabb(new Vec3(5, 1, 1), box), 1e-9);
        // Inside box -> 0.
        assertEquals(0.0D, ActorPolicy.distanceSqrPointToAabb(new Vec3(11, 1, 1), box), 1e-9);
    }
}
