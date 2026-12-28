package com.otectus.magicnpcs.gametest;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.otectus.magicnpcs.compat.BridgeStatus;
import com.otectus.magicnpcs.compat.IronsCompat;
import com.otectus.magicnpcs.core.SchoolData;
import com.otectus.magicnpcs.core.adapter.NpcAdapter;
import com.otectus.magicnpcs.core.adapter.NpcAdapters;
import com.otectus.magicnpcs.core.assignment.ActorPolicy;
import com.otectus.magicnpcs.core.assignment.HostPolicyHooks;
import com.otectus.magicnpcs.core.loadout.LoadoutManager;
import com.otectus.magicnpcs.core.loadout.LoadoutParser;
import com.otectus.magicnpcs.core.loadout.LoadoutProblem;
import com.otectus.magicnpcs.core.loadout.LoadoutRecord;
import com.otectus.magicnpcs.core.loadout.LoadoutSourceTier;
import com.otectus.magicnpcs.core.persistence.FieldRecords;
import com.otectus.magicnpcs.core.training.FieldAdvancements;
import com.otectus.magicnpcs.core.training.LessonAction;
import com.otectus.magicnpcs.core.training.TrainingCatalog;
import com.otectus.magicnpcs.integration.irons.IronsCastingTests;
import com.otectus.magicnpcs.registry.MagicNpcsItems;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.npc.Villager;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * GameTest harness. Run with {@code ./gradlew runGameTestServer}; the
 * {@code build.gradle} {@code gameTestServer} run target gates on the
 * {@code magicnpcs} namespace so unrelated mods' tests do not run.
 *
 * <p>Running {@code runGameTestServer} <b>offline</b> (no Iron's/Recruits) already
 * verifies the most important thing: the mod <b>boots</b> in a real server — the
 * log shows {@code magicnpcs … DONE} + "Started game test server", proving
 * {@code mods.toml} is valid, the mod boots with both optional dependencies absent,
 * the config registers, and the "Iron's absent → spellcasting disabled, no crash"
 * soft-dep path holds.
 *
 * <p>{@link #bootSanity} runs on the shipped {@code platform} structure template
 * ({@code data/magicnpcs/structures/platform.nbt}) and passes offline.
 *
 * <p>The casting scenarios below ({@link #skeletonCastsMagicMissile}, {@link #recruitCasts})
 * need the full runtime (Iron's + Curios + PlayerAnimator,
 * and Recruits for the recruit cases), which is not present in the dev environment — see
 * {@code docs/dev-runtime.md}. Each is gated through {@link PositiveProfile#require}, which decides
 * between the two runs this harness supports:
 *
 * <ul>
 *   <li><b>Absence smoke run</b> (no profile selected): an absent Iron's makes the test succeed
 *       immediately, so the offline run stays green and proves the soft-dependency path.</li>
 *   <li><b>Required-positive run</b> ({@code -PtestRuntimeProfile=<name>}): the profile names the mods
 *       that must be loaded, and a test whose host is missing <em>fails</em> naming it, instead of
 *       quietly reporting success. {@code verifyPositiveGameTests} then rejects a run in which no
 *       positive path executed at all — the MN-015 hole, where a green report and a report where
 *       nothing ran looked identical.</li>
 * </ul>
 */
@GameTestHolder("magicnpcs")
@PrefixGameTestTemplate(false)
public final class MagicNpcsGameTests {

    private MagicNpcsGameTests() {
    }

    /** Offline boot check: the mod loads and the gametest server starts cleanly. */
    @GameTest(template = "platform")
    public static void bootSanity(GameTestHelper helper) {
        helper.succeed();
    }

    /**
     * 0.9.0: a loadout for a mod that is not installed is SKIPPED, not REJECTED (I1).
     *
     * <p>Runs through {@link LoadoutManager#liveChecks()} rather than a stub, because the thing worth
     * proving is that the live {@code ModList} path answers "absent" for an absent namespace — the unit
     * tests already cover the parser's branches.
     */
    @GameTest(template = "platform")
    public static void absentModLoadoutIsSkippedNotRejected(GameTestHelper helper) {
        JsonElement json = JsonParser.parseString("""
                {
                  "entity_type": "magicnpcs_test_absent:thing",
                  "spells": [ { "spell": "irons_spellbooks:magic_missile" } ]
                }""");
        LoadoutRecord record = LoadoutParser.parse(ResourceLocation.fromNamespaceAndPath("magicnpcs", "absent_mod_test"),
                json, "<gametest>", LoadoutSourceTier.DATAPACK, false, null, null,
                LoadoutManager.liveChecks());
        if (record.status() != LoadoutRecord.Status.INAPPLICABLE) {
            helper.fail("expected INAPPLICABLE for an absent mod, got " + record.status());
            return;
        }
        for (LoadoutProblem problem : record.problems()) {
            if (problem.severity() == LoadoutProblem.Severity.ERROR) {
                helper.fail("an absent mod must not produce an error: " + problem.describe());
                return;
            }
        }
        helper.succeed();
    }

    // --- Runtime casting checks (require Iron's; recruit cases also require Recruits) ---
    //
    // Each asks PositiveProfile whether its host is required and, only then, delegates to the
    // Iron's-side IronsCastingTests (lazily classloaded, so the offline run never touches Iron's).
    // Without Iron's and without a selected profile they succeed immediately (skip) and are counted
    // as skips; under a profile that requires Iron's they fail, naming it. Marked required=false so a
    // runtime-specific flake never fails the whole smoke suite; the offline boot gate (bootSanity)
    // stays required, and verifyPositiveGameTests is what makes the positive run's counts binding.

    /** Universal path: a skeleton with the shipped loadout spends mana casting at a target. */
    @GameTest(template = "platform", timeoutTicks = 200, required = false)
    public static void skeletonCastsMagicMissile(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "skeletonCastsMagicMissile")) {
            return;
        }
        IronsCastingTests.skeletonCastsMagicMissile(helper);
    }

    /**
     * Target spells: Iron's pre-cast helpers raycast along the caster's facing, so a caster spawned
     * looking away from its target must still start the cast — the session snaps facing first.
     */
    @GameTest(template = "platform", timeoutTicks = 200, required = false)
    public static void targetSpellStartsWhenCasterFacesAway(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "targetSpellStartsWhenCasterFacesAway")) {
            return;
        }
        IronsCastingTests.targetSpellStartsWhenCasterFacesAway(helper);
    }

    /**
     * Cast-chance gate: with the global castChance forced to 0, a caster never spends mana. Runs in
     * its own batch — it mutates the shared {@code castChance} config, so isolating it keeps it from
     * starving the concurrently-running casting tests in the default batch (and vice-versa).
     */
    @GameTest(template = "platform", timeoutTicks = 200, required = false, batch = "globalCastChance")
    public static void castChanceZeroNeverCasts(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "castChanceZeroNeverCasts")) {
            return;
        }
        IronsCastingTests.castChanceZeroNeverCasts(helper);
    }

    /** Reactive condition: an execute spell fires only after the target drops below its HP threshold. */
    @GameTest(template = "platform", timeoutTicks = 200, required = false)
    public static void executeConditionGatesCast(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "executeConditionGatesCast")) {
            return;
        }
        IronsCastingTests.executeConditionGatesCast(helper);
    }

    /** Aim fix: a caster facing away fires a projectile toward the target on the windup=0 path. */
    @GameTest(template = "platform", timeoutTicks = 200, required = false)
    public static void windupAimsAtTarget(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "windupAimsAtTarget")) {
            return;
        }
        IronsCastingTests.windupAimsAtTarget(helper);
    }

    /**
     * Focus gate: empty-handed blocks casting; holding a tagged focus allows it. Runs in its own batch
     * — it toggles the shared {@code requireSpellFocus} config, which would otherwise block the
     * empty-handed casters in the default batch's casting tests.
     */
    @GameTest(template = "platform", timeoutTicks = 200, required = false, batch = "requireFocus")
    public static void focusGateRequiresHeldFocus(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "focusGateRequiresHeldFocus")) {
            return;
        }
        IronsCastingTests.focusGateRequiresHeldFocus(helper);
    }

    /** Bad-id convenience: a bare spell id auto-resolves under irons_spellbooks and casts. */
    @GameTest(template = "platform", timeoutTicks = 200, required = false)
    public static void bareSpellIdAutoNamespaces(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "bareSpellIdAutoNamespaces")) {
            return;
        }
        IronsCastingTests.bareSpellIdAutoNamespaces(helper);
    }

    /** Per-spell cast_chance=0 blocks casting even when the global castChance is 1. */
    @GameTest(template = "platform", timeoutTicks = 200, required = false)
    public static void perSpellCastChanceZeroNeverCasts(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "perSpellCastChanceZeroNeverCasts")) {
            return;
        }
        IronsCastingTests.perSpellCastChanceZeroNeverCasts(helper);
    }

    /** Target-data fix: devour (target-entity spell) casts once the bridge supplies TargetEntityCastData. */
    @GameTest(template = "platform", timeoutTicks = 200, required = false)
    public static void devourCastsWithTargetData(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "devourCastsWithTargetData")) {
            return;
        }
        IronsCastingTests.devourCastsWithTargetData(helper);
    }

    /** Long-cast lifecycle: a LONG spell (root) fires after its cast time, not instantly. */
    @GameTest(template = "platform", timeoutTicks = 200, required = false)
    public static void longCastCompletesAfterCastTime(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "longCastCompletesAfterCastTime")) {
            return;
        }
        IronsCastingTests.longCastCompletesAfterCastTime(helper);
    }

    /** Stomp handling: the forward ground-AoE spawns in front of the caster, toward the target. */
    @GameTest(template = "platform", timeoutTicks = 200, required = false)
    public static void stompAoeFiresForward(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "stompAoeFiresForward")) {
            return;
        }
        IronsCastingTests.stompAoeFiresForward(helper);
    }

    // --- 0.6.0 behaviour changes (W1/W2/W3b) ---

    /**
     * W2: a witch casts even though its own {@code RangedAttackGoal} sits at the same priority holding
     * the LOOK flag — and keeps that goal.
     */
    @GameTest(template = "platform", timeoutTicks = 300, required = false)
    public static void witchCastsAlongsideItsRangedGoal(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "witchCastsAlongsideItsRangedGoal")) {
            return;
        }
        IronsCastingTests.witchCastsAlongsideItsRangedGoal(helper);
    }

    /** W2/W3: a bow skeleton both shoots arrows and casts, instead of casting in place of shooting. */
    @GameTest(template = "platform", timeoutTicks = 400, required = false)
    public static void skeletonShootsAndCasts(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "skeletonShootsAndCasts")) {
            return;
        }
        IronsCastingTests.skeletonShootsAndCasts(helper);
    }

    /** W1: a wounded caster with no target self-heals. */
    @GameTest(template = "platform", timeoutTicks = 400, required = false, batch = "outOfCombatSupport")
    public static void woundedCasterHealsOutOfCombat(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "woundedCasterHealsOutOfCombat")) {
            return;
        }
        IronsCastingTests.woundedCasterHealsOutOfCombat(helper);
    }

    /** W1 anti-loop guard: a full-health caster with no target never casts. */
    @GameTest(template = "platform", timeoutTicks = 400, required = false, batch = "outOfCombatSupport")
    public static void fullHealthCasterNeverCastsOutOfCombat(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "fullHealthCasterNeverCastsOutOfCombat")) {
            return;
        }
        IronsCastingTests.fullHealthCasterNeverCastsOutOfCombat(helper);
    }

    /** W1 acceptance criterion: ATTACK spells are never selected without a target. */
    @GameTest(template = "platform", timeoutTicks = 400, required = false, batch = "outOfCombatSupport")
    public static void attackSpellIsNeverCastWithoutATarget(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "attackSpellIsNeverCastWithoutATarget")) {
            return;
        }
        IronsCastingTests.attackSpellIsNeverCastWithoutATarget(helper);
    }

    /** W3(b): a configured cooldown corresponds to real game ticks, not roughly double. */
    @GameTest(template = "platform", timeoutTicks = 500, required = false)
    public static void cooldownIsMeasuredInRealGameTicks(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "cooldownIsMeasuredInRealGameTicks")) {
            return;
        }
        IronsCastingTests.cooldownIsMeasuredInRealGameTicks(helper);
    }

    /** Adapter path: a Villager Recruit casts (requires both Iron's and Recruits). */
    @GameTest(template = "platform", timeoutTicks = 200, required = false, batch = "recruits")
    public static void recruitCasts(GameTestHelper helper) {
        if (!PositiveProfile.requireAll(helper, "recruitCasts", IronsCompat.MODID, "recruits")) {
            return;
        }
        IronsCastingTests.recruitCasts(helper);
    }

    /**
     * Luminous hypothesis stand-in: a foreign MOVE+LOOK ranged goal at a strictly better priority than
     * the casting goal must not starve it under the default coexist policy.
     */
    @GameTest(template = "platform", timeoutTicks = 200, required = false)
    public static void castingGoalStartsUnderStrictlyHigherPriorityLookGoal(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "castingGoalStartsUnderStrictlyHigherPriorityLookGoal")) {
            return;
        }
        IronsCastingTests.castingGoalStartsUnderStrictlyHigherPriorityLookGoal(helper);
    }

    /**
     * Luminous hypothesis stand-in: a goal class from an uncompilable mod is reachable by pattern
     * alone, gates "yield", and survives a suppress/release round trip unchanged.
     */
    @GameTest(template = "platform", timeoutTicks = 100, required = false)
    public static void patternRecognisedForeignGoalHonoursSuppressAndYield(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "patternRecognisedForeignGoalHonoursSuppressAndYield")) {
            return;
        }
        IronsCastingTests.patternRecognisedForeignGoalHonoursSuppressAndYield(helper);
    }

    /**
     * Luminous hypothesis stand-in: a wiped goal selector is detected as no longer intact and a
     * queued reconcile restores exactly one working casting goal.
     */
    @GameTest(template = "platform", timeoutTicks = 200, required = false, batch = "isolated_goalWipeIsDetectedAndRepairedThroughReconcile")
    public static void goalWipeIsDetectedAndRepairedThroughReconcile(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "goalWipeIsDetectedAndRepairedThroughReconcile")) {
            return;
        }
        IronsCastingTests.goalWipeIsDetectedAndRepairedThroughReconcile(helper);
    }

    /**
     * Luminous hypothesis stand-in: a caster whose AI never runs the goal selector is reported by
     * {@code /magicnpcs why} as a stale heartbeat, not as a passing gate.
     */
    @GameTest(template = "platform", timeoutTicks = 150, required = false)
    public static void whyReportsStaleHeartbeatWhenGoalIsNeverEvaluated(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "whyReportsStaleHeartbeatWhenGoalIsNeverEvaluated")) {
            return;
        }
        IronsCastingTests.whyReportsStaleHeartbeatWhenGoalIsNeverEvaluated(helper);
    }

    /**
     * The 0.6.1 report: a mob that was already loaded when the datapack arrived must become a caster.
     *
     * <p>Marked {@code required = true}: this is the regression the corrective release exists for, and
     * a test that is allowed to skip is a test that cannot hold a fix in place. It still self-skips
     * when Iron's is absent, but in a dependency-present run it must pass.
     */
    @GameTest(template = "platform", timeoutTicks = 100, batch = "isolated_existingMobBecomesCasterOnReconcile")
    public static void existingMobBecomesCasterOnReconcile(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "existingMobBecomesCasterOnReconcile")) {
            return;
        }
        IronsCastingTests.existingMobBecomesCasterOnReconcile(helper);
    }

    /** A reload must not refill mana or clear cooldowns. */
    @GameTest(template = "platform", timeoutTicks = 100, batch = "isolated_reconcilePreservesManaAndCooldowns")
    public static void reconcilePreservesManaAndCooldowns(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "reconcilePreservesManaAndCooldowns")) {
            return;
        }
        IronsCastingTests.reconcilePreservesManaAndCooldowns(helper);
    }

    /** Turning the master switch off stops an already-installed goal, not just future ones. */
    @GameTest(template = "platform", timeoutTicks = 100, batch = "isolated_masterSwitchBlocksInstalledGoal")
    public static void masterSwitchBlocksInstalledGoal(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "masterSwitchBlocksInstalledGoal")) {
            return;
        }
        IronsCastingTests.masterSwitchBlocksInstalledGoal(helper);
    }

    /** native_attack "suppress" hands the mob's own attack goals back when it is released. */
    @GameTest(template = "platform", timeoutTicks = 100)
    public static void nativeAttackSuppressionIsReversible(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "nativeAttackSuppressionIsReversible")) {
            return;
        }
        IronsCastingTests.nativeAttackSuppressionIsReversible(helper);
    }

    /** A pure caster backs away from a target inside its minimum range. */
    @GameTest(template = "platform", timeoutTicks = 200, batch = "isolated_casterKeepsItsDistance")
    public static void casterKeepsItsDistance(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "casterKeepsItsDistance")) {
            return;
        }
        IronsCastingTests.casterKeepsItsDistance(helper);
    }

    /** With native_attack=coexist the movement goal stands down — no change for existing worlds. */
    @GameTest(template = "platform", timeoutTicks = 100, batch = "isolated_movementStandsDownWhenNotSuppressed")
    public static void movementStandsDownWhenNotSuppressed(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "movementStandsDownWhenNotSuppressed")) {
            return;
        }
        IronsCastingTests.movementStandsDownWhenNotSuppressed(helper);
    }

    /** A caster holds position while channelling, so it does not throw away its own aim. */
    @GameTest(template = "platform", timeoutTicks = 100, batch = "isolated_casterDoesNotMoveWhileChannelling")
    public static void casterDoesNotMoveWhileChannelling(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "casterDoesNotMoveWhileChannelling")) {
            return;
        }
        IronsCastingTests.casterDoesNotMoveWhileChannelling(helper);
    }

    /** A tamed companion ordered to sit does not cast. */
    @GameTest(template = "platform", timeoutTicks = 100)
    public static void sittingPetDoesNotCast(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "sittingPetDoesNotCast")) {
            return;
        }
        IronsCastingTests.sittingPetDoesNotCast(helper);
    }

    /** A spell with no verified mob-cast strategy is refused before anything is spent. */
    @GameTest(template = "platform", timeoutTicks = 100)
    public static void unsupportedSpellIsNotCastAndCostsNoMana(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "unsupportedSpellIsNotCastAndCostsNoMana")) {
            return;
        }
        IronsCastingTests.unsupportedSpellIsNotCastAndCostsNoMana(helper);
    }

    /** 0.6.1: an unmapped profession must not permanently disqualify a villager from ever casting. */
    @GameTest(template = "platform", timeoutTicks = 100, required = false)
    public static void unmappedProfessionVillagerStaysRecheckable(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "unmappedProfessionVillagerStaysRecheckable")) {
            return;
        }
        IronsCastingTests.unmappedProfessionVillagerStaysRecheckable(helper);
    }

    /** 0.6.1: a hand-set school outranks an explicit loadout and survives the chunk-reload round trip. */
    @GameTest(template = "platform", timeoutTicks = 100, required = false)
    public static void manualSchoolSurvivesReinjection(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "manualSchoolSurvivesReinjection")) {
            return;
        }
        IronsCastingTests.manualSchoolSurvivesReinjection(helper);
    }

    /** 0.6.1: "clear" must stay cleared across a reload, not just until the chunk unloads. */
    @GameTest(template = "platform", timeoutTicks = 100, required = false)
    public static void manualClearStaysCleared(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "manualClearStaysCleared")) {
            return;
        }
        IronsCastingTests.manualClearStaysCleared(helper);
    }

    /** 0.9.0: cast_time_multiplier 0.5 turns Gravity Fissure's 15-tick charge into 8 real ticks. */
    @GameTest(template = "platform", timeoutTicks = 300, required = false, batch = "castTimeHalf")
    public static void gravityFissureHalfMultiplierCastsInEightTicks(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "gravityFissureHalfMultiplierCastsInEightTicks")) {
            return;
        }
        IronsCastingTests.gravityFissureHalfMultiplierCastsInEightTicks(helper);
    }

    /** 0.9.0: windup and an absolute cast_time are separate delays, and absolute beats the multiplier. */
    @GameTest(template = "platform", timeoutTicks = 300, required = false, batch = "castTimeAbsolute")
    public static void gravityFissureAbsoluteSixWithWindupSix(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "gravityFissureAbsoluteSixWithWindupSix")) {
            return;
        }
        IronsCastingTests.gravityFissureAbsoluteSixWithWindupSix(helper);
    }

    /** 0.9.0: an entry with neither override charges for exactly Iron's effective cast time. */
    @GameTest(template = "platform", timeoutTicks = 300, required = false, batch = "castTimeDefault")
    public static void noOverrideKeepsIronsEffectiveDuration(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "noOverrideKeepsIronsEffectiveDuration")) {
            return;
        }
        IronsCastingTests.noOverrideKeepsIronsEffectiveDuration(helper);
    }

    /** 0.9.0: a scripted (SCRIPT-source) cast keeps Iron's timing, not the loadout's override. */
    @GameTest(template = "platform", timeoutTicks = 200, required = false)
    public static void scriptedCastIgnoresLoadoutOverride(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "scriptedCastIgnoresLoadoutOverride")) {
            return;
        }
        IronsCastingTests.scriptedCastIgnoresLoadoutOverride(helper);
    }

    /** 0.9.0: the cast session advances at most once per game tick, however often the goal is ticked. */
    @GameTest(template = "platform", timeoutTicks = 200, required = false)
    public static void sameTickDoubleTickIsIgnored(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "sameTickDoubleTickIsIgnored")) {
            return;
        }
        IronsCastingTests.sameTickDoubleTickIsIgnored(helper);
    }

    // --- 0.9.0: out-of-combat SUPPORT regression coverage (ADR 0005) ---

    /** 0.9.0: a wounded caster with no target completes a self-heal and gains health. */
    @GameTest(template = "platform", timeoutTicks = 400, required = false, batch = "outOfCombatSupport")
    public static void woundedIdleCasterSelfHeals(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "woundedIdleCasterSelfHeals")) {
            return;
        }
        IronsCastingTests.woundedIdleCasterSelfHeals(helper);
    }

    /**
     * 0.9.0: with supportOutOfCombat off, an idle wounded caster never starts a cast. Runs in its own
     * batch — it flips the shared config, which would otherwise stop the idle casters in the default
     * batch from ever casting.
     */
    @GameTest(template = "platform", timeoutTicks = 400, required = false, batch = "supportOutOfCombat")
    public static void supportOutOfCombatDisabledNeverCasts(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "supportOutOfCombatDisabledNeverCasts")) {
            return;
        }
        IronsCastingTests.supportOutOfCombatDisabledNeverCasts(helper);
    }

    /** 0.9.0: acquiring a target is served at the combat cadence, not the idle one. */
    @GameTest(template = "platform", timeoutTicks = 400, required = false, batch = "outOfCombatSupport")
    public static void targetAcquisitionUsesCombatCadence(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "targetAcquisitionUsesCombatCadence")) {
            return;
        }
        IronsCastingTests.targetAcquisitionUsesCombatCadence(helper);
    }

    /** 0.9.0: an out-of-combat self-heal plays no wind-up telegraph. */
    @GameTest(template = "platform", timeoutTicks = 400, required = false, batch = "outOfCombatSupport")
    public static void outOfCombatHealSkipsTelegraph(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "outOfCombatHealSkipsTelegraph")) {
            return;
        }
        IronsCastingTests.outOfCombatHealSkipsTelegraph(helper);
    }

    /** 0.9.0: an idle caster with no mana waits for it, then heals. */
    @GameTest(template = "platform", timeoutTicks = 400, required = false, batch = "outOfCombatSupport")
    public static void outOfCombatHealWaitsForMana(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "outOfCombatHealWaitsForMana")) {
            return;
        }
        IronsCastingTests.outOfCombatHealWaitsForMana(helper);
    }
    /**
     * 0.9.0: a {@code spells.capabilityOverrides} entry promotes an Iron's spell the built-in table
     * marks unsupported. Its own batch, because it mutates shared config while it runs.
     */
    @GameTest(template = "platform", timeoutTicks = 200, required = false, batch = "capabilityOverrides")
    public static void capabilityOverrideEnablesUnsupportedIronsSpell(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "capabilityOverrideEnablesUnsupportedIronsSpell")) {
            return;
        }
        IronsCastingTests.capabilityOverrideEnablesUnsupportedIronsSpell(helper);
    }

    // --- 0.9.1 regression wrappers (roadmap REG-01, REG-03, REG-05) -----------------------------

    /** REG-05: a cast started from inside a completion callback must not corrupt the driver. */
    @GameTest(template = "platform", timeoutTicks = 200, required = false)
    public static void callbackCreatedCastDoesNotCorruptTheDetachedDriver(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID,
                "callbackCreatedCastDoesNotCorruptTheDetachedDriver")) {
            return;
        }
        IronsCastingTests.callbackCreatedCastDoesNotCorruptTheDetachedDriver(helper);
    }

    /** REG-03: competing requests for one caster accept at most one session and charge it once. */
    @GameTest(template = "platform", timeoutTicks = 200, required = false)
    public static void competingRequestsProduceAtMostOneAcceptedSession(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID,
                "competingRequestsProduceAtMostOneAcceptedSession")) {
            return;
        }
        IronsCastingTests.competingRequestsProduceAtMostOneAcceptedSession(helper);
    }

    /** REG-01: an alias spelling and the canonical id share one cooldown. */
    @GameTest(template = "platform", timeoutTicks = 200, required = false)
    public static void anAliasAndItsCanonicalFormShareOneCooldown(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID,
                "anAliasAndItsCanonicalFormShareOneCooldown")) {
            return;
        }
        IronsCastingTests.anAliasAndItsCanonicalFormShareOneCooldown(helper);
    }

    // --- 0.9.2 standalone, practical care, A20, and MCA positive GameTests ----------------------

    /** Q02/R15: catalog, Field Wrap recipe, conditional Tome recipe, and conditional advancements match runtime. */
    @GameTest(template = "platform", timeoutTicks = 40)
    public static void fieldOnlyCatalogAndRecipesLoadCleanly(GameTestHelper helper) {
        if (!PositiveProfile.requireStandalone(helper, "fieldOnlyCatalogAndRecipesLoadCleanly")) {
            return;
        }
        TrainingCatalog cat = TrainingCatalog.current();
        if (cat.enabledLessons().size() != 8) {
            helper.fail("expected 8 enabled lessons, got " + cat.enabledLessons().size());
            return;
        }
        if (cat.allRoles().size() != 6) {
            helper.fail("expected 6 resident roles, got " + cat.allRoles().size());
            return;
        }
        var recipes = helper.getLevel().getServer().getRecipeManager();
        if (recipes.byKey(ResourceLocation.fromNamespaceAndPath("magicnpcs", "field_wrap")).isEmpty()) {
            helper.fail("missing magicnpcs:field_wrap recipe");
            return;
        }
        boolean hasIrons = IronsCompat.isLoaded();
        boolean hasVanillaTome = recipes.byKey(ResourceLocation.fromNamespaceAndPath("magicnpcs", "school_tome")).isPresent();
        boolean hasIronsTome = recipes.byKey(ResourceLocation.fromNamespaceAndPath("magicnpcs", "school_tome_irons")).isPresent();
        if (hasIrons && (!hasIronsTome || hasVanillaTome)) {
            helper.fail("with Iron's loaded expected school_tome_irons only; irons=" + hasIronsTome + " vanilla=" + hasVanillaTome);
            return;
        }
        if (!hasIrons && (!hasVanillaTome || hasIronsTome)) {
            helper.fail("without Iron's expected vanilla school_tome only; irons=" + hasIronsTome + " vanilla=" + hasVanillaTome);
            return;
        }
        var advs = helper.getLevel().getServer().getAdvancements();
        if (advs.get(FieldAdvancements.ROOT) == null
                || advs.get(FieldAdvancements.SUPPLY) == null
                || advs.get(FieldAdvancements.TEACH) == null
                || advs.get(FieldAdvancements.RESCUE) == null) {
            helper.fail("one or more unconditional field advancements missing");
            return;
        }
        boolean hasLearnAdv = advs.get(FieldAdvancements.LEARN) != null;
        boolean hasDefendAdv = advs.get(FieldAdvancements.DEFEND) != null;
        if (hasIrons != hasLearnAdv || hasIrons != hasDefendAdv) {
            helper.fail("conditional Iron's advancements mismatch: hasIrons=" + hasIrons
                    + " learn=" + hasLearnAdv + " defend=" + hasDefendAdv);
            return;
        }
        if (!MagicNpcsItems.FIELD_WRAP.isBound() || !MagicNpcsItems.SCHOOL_TOME.isBound()) {
            helper.fail("expected both SCHOOL_TOME and FIELD_WRAP items registered");
            return;
        }
        helper.succeed();
    }

    /** A20: read-only SchoolData/Loadout/ActorPolicy checks must NEVER allocate NeoForgeData NBT. */
    @GameTest(template = "platform", timeoutTicks = 40)
    public static void readOnlyPolicyChecksNeverCreateForgeData(GameTestHelper helper) {
        if (!PositiveProfile.requireStandalone(helper, "readOnlyPolicyChecksNeverCreateForgeData")) {
            return;
        }
        // 1. Live spawned villager: Magic NPCs' own read-only queries must never create persistentData or magicnpcs{}.
        Villager v = helper.spawn(EntityType.VILLAGER, new BlockPos(2, 2, 2));
        v.setAge(0); // adult
        boolean hadDataFromSpawnListeners = SchoolData.peekPersistentData(v) != null;
        SchoolData.mode(v);
        SchoolData.getSchool(v);
        SchoolData.hasRolled(v);
        LoadoutManager.peek(v);
        ActorPolicy.checkEligibility(v, false);
        if (SchoolData.hasPersistentRoot(v)) {
            helper.fail("read-only queries created magicnpcs NBT root on an untouched entity (A20 regression)");
            return;
        }
        if (!hadDataFromSpawnListeners && SchoolData.peekPersistentData(v) != null) {
            helper.fail("read-only queries created NeoForgeData NBT on an untouched entity (A20 regression)");
            return;
        }

        // 2. Guaranteed-clean unjoined villager (unaffected by third-party EntityJoinLevelEvent listeners):
        //    persistentData must start null and stay null after all read-only queries.
        Villager fresh = EntityType.VILLAGER.create(helper.getLevel());
        if (fresh == null) {
            helper.fail("could not instantiate fresh Villager for A20 check");
            return;
        }
        fresh.setAge(0);
        if (SchoolData.peekPersistentData(fresh) != null) {
            helper.fail("freshly created Villager unexpectedly had NeoForgeData before queries");
            return;
        }
        SchoolData.mode(fresh);
        SchoolData.getSchool(fresh);
        SchoolData.hasRolled(fresh);
        LoadoutManager.peek(fresh);
        ActorPolicy.checkEligibility(fresh, false);
        if (SchoolData.peekPersistentData(fresh) != null) {
            v.discard();
            helper.fail("read-only queries allocated NeoForgeData NBT on a clean Villager (A20 regression)");
            return;
        }
        v.discard();
        helper.succeed();
    }

    /** Q02/R07: practical First aid heals a calm wounded helper, spends 1 wrap, marks demonstrated, sets cooldown. */
    @GameTest(template = "platform", timeoutTicks = 100, batch = "fieldCare")
    public static void practicalFieldCareHealsCalmWoundedHelper(GameTestHelper helper) {
        if (!PositiveProfile.requireStandalone(helper, "practicalFieldCareHealsCalmWoundedHelper")) {
            return;
        }
        ServerLevel sl = helper.getLevel();
        Mob v = spawnFieldCareHelper(helper, sl, new BlockPos(2, 2, 2));
        v.setHealth(8.0F);
        FieldRecords records = FieldRecords.get(sl);
        long now = sl.getServer().overworld().getGameTime();
        FieldRecords.ActorRecord ar = records.getOrCreateActor(v.getUUID(), ActorPolicy.identityDomain(v), sl.getSeed(), now);
        ar.equipLesson(LessonAction.DRESS_WOUNDS.builtInLessonId(), java.util.UUID.randomUUID());
        ar.setWrapUses(2);
        records.markModified();

        helper.succeedWhen(() -> {
            if (v.getHealth() < 11.5F) {
                helper.fail("expected First aid to heal helper from 8 HP to >=12 HP, current=" + v.getHealth());
                return;
            }
            if (ar.wrapUses() != 1) {
                helper.fail("expected 1 wrap remaining after one First aid use, got " + ar.wrapUses());
                return;
            }
            if (!ar.demonstrated()) {
                helper.fail("expected First aid lesson marked demonstrated after first success");
                return;
            }
            FieldRecords.EconomyRecord econ = records.peekEconomy(v.getUUID());
            long liveNow = sl.getServer().overworld().getGameTime();
            if (econ == null || econ.recipientCareRemaining(liveNow) <= 0L) {
                helper.fail("expected 200-tick shared recipient care cooldown after First aid");
            }
        });
    }

    /** Q02/R07: practical Stop, drop and roll extinguishes a burning helper and spends 1 wrap. */
    @GameTest(template = "platform", timeoutTicks = 100, batch = "fieldCare")
    public static void practicalFieldCareExtinguishesBurningVillager(GameTestHelper helper) {
        if (!PositiveProfile.requireStandalone(helper, "practicalFieldCareExtinguishesBurningVillager")) {
            return;
        }
        ServerLevel sl = helper.getLevel();
        Mob v = spawnFieldCareHelper(helper, sl, new BlockPos(2, 2, 2));
        v.igniteForSeconds(15.0F);
        FieldRecords records = FieldRecords.get(sl);
        long now = sl.getServer().overworld().getGameTime();
        FieldRecords.ActorRecord ar = records.getOrCreateActor(v.getUUID(), ActorPolicy.identityDomain(v), sl.getSeed(), now);
        ar.equipLesson(LessonAction.PUT_OUT_FLAMES.builtInLessonId(), java.util.UUID.randomUUID());
        ar.setWrapUses(2);
        records.markModified();

        helper.succeedWhen(() -> {
            if (v.isOnFire()) {
                helper.fail("expected Put out flames to extinguish helper");
                return;
            }
            if (ar.wrapUses() != 1 || !ar.demonstrated()) {
                helper.fail("expected 1 wrap left and demonstrated=true, got wraps="
                        + ar.wrapUses() + " demo=" + ar.demonstrated());
            }
        });
    }

    /**
     * Spawn an eligible adult helper for practical field-care tests: uses {@code mca:female_villager}
     * directly when MCA Reborn is loaded (since MCA replaces vanilla {@code EntityType.VILLAGER} on join),
     * or a vanilla adult {@code Villager} otherwise.
     */
    private static Mob spawnFieldCareHelper(GameTestHelper helper, ServerLevel sl, BlockPos rel) {
        EntityType<?> mcaType = BuiltInRegistries.ENTITY_TYPE
                .getOptional(ResourceLocation.fromNamespaceAndPath("mca", "female_villager")).orElse(null);
        if (mcaType != null) {
            var created = mcaType.create(sl);
            if (created instanceof Mob m) {
                if (m instanceof net.minecraft.world.entity.AgeableMob am) {
                    am.setAge(0);
                }
                BlockPos abs = helper.absolutePos(rel);
                m.setPos(abs.getX() + 0.5, abs.getY(), abs.getZ() + 0.5);
                sl.addFreshEntity(m);
                return m;
            }
        }
        Villager v = helper.spawn(EntityType.VILLAGER, rel);
        v.setAge(0);
        return v;
    }

    /** Q23/R10: when MCA Reborn is loaded, McaBinding is operational and McaAdapter pins and protects residents. */
    @GameTest(template = "platform", timeoutTicks = 60, required = false, batch = "fieldCare")
    public static void mcaBridgeStatusAndAdapterVerified(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, "mca", "mcaBridgeStatusAndAdapterVerified")) {
            return;
        }
        BridgeStatus status = BridgeStatus.get("mca");
        if (status == null || !status.isOperational()) {
            helper.fail("expected operational MCA bridge, got " + status);
            return;
        }
        HostPolicyHooks.McaHook hook = HostPolicyHooks.mca().orElse(null);
        if (hook == null || !hook.isOperational()) {
            helper.fail("expected operational McaHook");
            return;
        }
        EntityType<?> mcaType = BuiltInRegistries.ENTITY_TYPE.getOptional(ResourceLocation.fromNamespaceAndPath("mca", "female_villager"))
                .orElse(null);
        if (mcaType == null) {
            PositiveProfile.missingHostCapability(helper, "mcaBridgeStatusAndAdapterVerified",
                    "mca:female_villager entity type not registered");
            return;
        }
        var created = mcaType.create(helper.getLevel());
        if (!(created instanceof Mob resident)) {
            helper.fail("mca:female_villager did not instantiate a Mob");
            return;
        }
        BlockPos abs = helper.absolutePos(new BlockPos(2, 2, 2));
        resident.setPos(abs.getX() + 0.5, abs.getY(), abs.getZ() + 0.5);
        helper.getLevel().addFreshEntity(resident);

        NpcAdapter resolved = NpcAdapters.resolve(resident);
        if (resolved.priority() < 120 || !resolved.movementPolicy(resident).pinned()) {
            helper.fail("expected McaAdapter (priority>=120, PINNED) on mca:female_villager, got "
                    + resolved + " priority=" + resolved.priority());
            return;
        }
        if (!hook.isMcaEntity(resident) || !hook.isVillagerEntity(resident) || hook.isZombieVillagerEntity(resident)) {
            helper.fail("McaHook misclassified real mca:female_villager");
            return;
        }
        // SE-007: ZombieVillagerEntityMCA must remain claimed (no casting) but NOT be treated as a living ally!
        EntityType<?> zombieType = BuiltInRegistries.ENTITY_TYPE.getOptional(ResourceLocation.fromNamespaceAndPath("mca", "male_zombie_villager"))
                .orElse(null);
        if (zombieType != null && zombieType.create(helper.getLevel()) instanceof Mob zombieMca) {
            zombieMca.setPos(abs.getX() + 2.5, abs.getY(), abs.getZ() + 0.5);
            helper.getLevel().addFreshEntity(zombieMca);
            NpcAdapter zombieAdapter = NpcAdapters.resolve(zombieMca);
            if (!hook.isMcaEntity(zombieMca) || hook.isVillagerEntity(zombieMca) || !hook.isZombieVillagerEntity(zombieMca)) {
                helper.fail("SE-007: McaHook misclassified mca:male_zombie_villager");
                return;
            }
            if (zombieAdapter.priority() < 120 || zombieAdapter.canCastNow(zombieMca) || zombieAdapter.canSupportCastNow(zombieMca)) {
                helper.fail("SE-007: mca:male_zombie_villager must stay claimed by McaAdapter and blocked from casting");
                return;
            }
            if (resolved.isAlly(resident, zombieMca)) {
                helper.fail("SE-007: McaAdapter.isAlly must return false for hostile mca:male_zombie_villager");
                return;
            }
            if (!hook.isGuardEnemy(resident, zombieMca)) {
                helper.fail("SE-007: McaResidentView.isGuardEnemy must accept hostile mca:male_zombie_villager");
                return;
            }
        }
        // SE-011: mcaactivities:active marker blocks training/calm support without blocking combat defense.
        resident.getPersistentData().putBoolean(com.otectus.magicnpcs.core.caster.NpcActivityMarkers.KEY_MCA_ACTIVITIES_ACTIVE, true);
        if (hook.isVerifiedAdultResident(resident)) {
            if (hook.dutyBlocker(resident, true, false) == null || hook.dutyBlocker(resident, false, false) == null) {
                helper.fail("SE-011: mcaactivities:active must block training and calm support in dutyBlocker");
                return;
            }
        }
        resident.getPersistentData().remove(com.otectus.magicnpcs.core.caster.NpcActivityMarkers.KEY_MCA_ACTIVITIES_ACTIVE);
        helper.succeed();
    }

    /** Q28/R14: when Runecraft MCA companion mods are loaded, their server-side bridges bind cleanly. */
    @GameTest(template = "platform", timeoutTicks = 60, required = false, batch = "fieldCare")
    public static void mcaCompanionsBridgesOperationalVerified(GameTestHelper helper) {
        if (!PositiveProfile.requireAll(helper, "mcaCompanionsBridgesOperationalVerified",
                "mca", "mcamobcompat", "mcacrime", "mcakingdoms", "mcaactivities")) {
            return;
        }
        for (String modId : new String[]{"mcamobcompat", "mcacrime", "mcakingdoms", "mcaactivities"}) {
            BridgeStatus st = BridgeStatus.get(modId);
            if (st == null || !st.isOperational()) {
                helper.fail("expected operational companion bridge for " + modId + ", got " + st);
                return;
            }
        }
        helper.succeed();
    }

    // --- 0.9.4 Phase A (F-01): Death Tome reproduction & population soak -------------------------

    @GameTest(template = "platform", timeoutTicks = 400, required = false, batch = "f01_single")
    public static void deathTomeReportedLoadoutBaseline(GameTestHelper helper) {
        if (!PositiveProfile.requireAll(helper, "deathTomeReportedLoadoutBaseline",
                IronsCompat.MODID, "twilightforest")) {
            return;
        }
        IronsCastingTests.deathTomeReportedLoadoutBaseline(helper);
    }

    @GameTest(template = "platform", timeoutTicks = 300, required = false, batch = "f01_soak")
    public static void deathTomePopulationSoak(GameTestHelper helper) {
        if (!PositiveProfile.requireAll(helper, "deathTomePopulationSoak",
                IronsCompat.MODID, "twilightforest")) {
            return;
        }
        IronsCastingTests.deathTomePopulationSoak(helper);
    }

    @GameTest(template = "platform", timeoutTicks = 220, required = false)
    public static void sharedRecoveryFloorSpacesDistinctSpells(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "sharedRecoveryFloorSpacesDistinctSpells")) {
            return;
        }
        IronsCastingTests.sharedRecoveryFloorSpacesDistinctSpells(helper);
    }

    @GameTest(template = "platform", timeoutTicks = 160, required = false)
    public static void spellErrorBackoffIsolatesOneSpellWithoutBlockingOthers(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID,
                "spellErrorBackoffIsolatesOneSpellWithoutBlockingOthers")) {
            return;
        }
        IronsCastingTests.spellErrorBackoffIsolatesOneSpellWithoutBlockingOthers(helper);
    }

    @GameTest(template = "platform", timeoutTicks = 100, required = false)
    public static void durableEconomySurvivesUnloadAndReload(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "durableEconomySurvivesUnloadAndReload")) {
            return;
        }
        IronsCastingTests.durableEconomySurvivesUnloadAndReload(helper);
    }

    // --- 0.9.4 Phase B (F-02): Phased offensive encounters ---------------------------------------

    @GameTest(template = "platform", timeoutTicks = 240, required = false, batch = "phasedBoss")
    public static void phasedBossTransitionsWithoutResettingCooldownsOrMana(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID,
                "phasedBossTransitionsWithoutResettingCooldownsOrMana")) {
            return;
        }
        IronsCastingTests.phasedBossTransitionsWithoutResettingCooldownsOrMana(helper);
    }

    @GameTest(template = "platform", timeoutTicks = 160, required = false, batch = "hpGatedAttack")
    public static void hpGatedAttackRequiresHostileTarget(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID, "hpGatedAttackRequiresHostileTarget")) {
            return;
        }
        IronsCastingTests.hpGatedAttackRequiresHostileTarget(helper);
    }

    // --- 0.9.4 Phase C (F-03): Verified built-in add-on manifests --------------------------------

    @GameTest(template = "platform", timeoutTicks = 120, required = false, batch = "addonManifests")
    public static void verifiedAddonSpellsWorkOutOfBoxAndRespectOverridesAndReload(GameTestHelper helper) {
        if (!PositiveProfile.requireAll(helper,
                "verifiedAddonSpellsWorkOutOfBoxAndRespectOverridesAndReload",
                IronsCompat.MODID, "iss_elden_ring", "aether_spellbooks")) {
            return;
        }
        IronsCastingTests.verifiedAddonSpellsWorkOutOfBoxAndRespectOverridesAndReload(helper);
    }

    // --- 1.0.0 Phase D: MCA: Kingdoms settlement mage commissioning ------------------------------

    @GameTest(template = "platform", timeoutTicks = 60, required = false, batch = "fieldCare")
    public static void kingdomsCommissionBridgeAndAuthorityVerified(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, "mcakingdoms", "kingdomsCommissionBridgeAndAuthorityVerified")) {
            return;
        }
        BridgeStatus status = BridgeStatus.get("mcakingdoms");
        if (status == null || !status.isOperational()
                || !status.capabilities().contains("mage_commissioning")) {
            helper.fail("expected operational mcakingdoms bridge with mage_commissioning capability, got " + status);
            return;
        }
        HostPolicyHooks.KingdomsHook hook = HostPolicyHooks.kingdoms().orElse(null);
        if (hook == null) {
            helper.fail("expected registered KingdomsHook");
            return;
        }
        // Outside a governed settlement in the test world, queryAuthority must resolve cleanly as NO_SETTLEMENT
        // (proving live SettlementAuthorityView binding works without throwing) and commission must refuse cleanly.
        ServerLevel sl = helper.getLevel();
        net.minecraft.world.entity.player.Player mock = helper.makeMockPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        if (mock instanceof net.minecraft.server.level.ServerPlayer sp) {
            HostPolicyHooks.KingdomsHook.SettlementAuthority auth =
                    hook.queryAuthority(sp, sl, helper.absolutePos(new BlockPos(2, 2, 2)));
            if (!auth.available()) {
                helper.fail("KingdomsHook.queryAuthority returned UNAVAILABLE on live mcakingdoms build");
                return;
            }
            if (auth.settlementFound()) {
                helper.fail("unexpected settlement found in empty GameTest world: " + auth);
                return;
            }
        }
        helper.succeed();
    }

    // --- 1.0.0 Pre-release Audit Regression GameTests --------------------------------------------

    /** MN-AUD-019: Put out flames never wastes Field Wraps while the burning helper stands in a fire block. */
    @GameTest(template = "platform", timeoutTicks = 140, batch = "fieldCareFireBlock")
    public static void putOutFlamesSkipsHelperStandingInFireBlock(GameTestHelper helper) {
        if (!PositiveProfile.requireStandalone(helper, "putOutFlamesSkipsHelperStandingInFireBlock")) {
            return;
        }
        ServerLevel sl = helper.getLevel();
        BlockPos baseRel = new BlockPos(1, 1, 1);
        BlockPos fireRel = new BlockPos(1, 2, 1);
        net.minecraft.world.level.block.state.BlockState oldBase = helper.getBlockState(baseRel);
        helper.setBlock(baseRel, net.minecraft.world.level.block.Blocks.NETHERRACK);
        helper.setBlock(fireRel, net.minecraft.world.level.block.Blocks.FIRE);

        Mob v = spawnFieldCareHelper(helper, sl, fireRel);
        v.setNoAi(false);
        v.setInvulnerable(true);
        var moveAttr = v.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED);
        if (moveAttr != null) {
            moveAttr.setBaseValue(0.0D);
        }
        v.igniteForSeconds(15.0F);

        FieldRecords records = FieldRecords.get(sl);
        long now = sl.getServer().overworld().getGameTime();
        FieldRecords.ActorRecord ar = records.getOrCreateActor(
                v.getUUID(), ActorPolicy.identityDomain(v), sl.getSeed(), now);
        ar.equipLesson(LessonAction.PUT_OUT_FLAMES.builtInLessonId(), java.util.UUID.randomUUID());
        ar.setWrapUses(2);
        records.markModified();

        helper.startSequence()
                .thenIdle(35)
                .thenExecute(() -> {
                    if (ar.wrapUses() != 2) {
                        v.discard();
                        helper.setBlock(fireRel, net.minecraft.world.level.block.Blocks.AIR);
                        helper.setBlock(baseRel, oldBase);
                        helper.fail("Put out flames must not consume wraps while standing inside a fire block; remaining="
                                + ar.wrapUses());
                        return;
                    }
                    helper.setBlock(fireRel, net.minecraft.world.level.block.Blocks.AIR);
                    helper.setBlock(baseRel, oldBase);
                    v.igniteForSeconds(15.0F);
                })
                .thenWaitUntil(() -> helper.assertTrue(ar.wrapUses() == 1 && !v.isOnFire(),
                        "Once out of the fire block, Put out flames should spend 1 wrap and extinguish; remaining="
                                + ar.wrapUses() + " burning=" + v.isOnFire()))
                .thenExecute(v::discard)
                .thenSucceed();
    }

    /** MN-AUD-012 / MN-AUD-018 / MN-AUD-024: positive Easy NPC entity adapter, BridgeStatus, and magicnpcs:cast action. */
    @GameTest(template = "platform", timeoutTicks = 120, required = false, batch = "easyNpc")
    public static void easyNpcAdapterAndCustomCastActionVerified(GameTestHelper helper) {
        if (!PositiveProfile.requireAll(helper, "easyNpcAdapterAndCustomCastActionVerified",
                IronsCompat.MODID, "easy_npc")) {
            return;
        }
        IronsCastingTests.easyNpcAdapterAndCustomCastActionVerified(helper);
    }

    /** MN-AUD-001 / MN-AUD-007 / MN-AUD-017: phased loadout + global_cast_cooldown survive CasterReconciler.reconcile. */
    @GameTest(template = "platform", timeoutTicks = 240, required = false, batch = "reconciledPhasedBoss")
    public static void reconciledPhasedLoadoutPreservesPhasesAndGlobalCooldown(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID,
                "reconciledPhasedLoadoutPreservesPhasesAndGlobalCooldown")) {
            return;
        }
        IronsCastingTests.reconciledPhasedLoadoutPreservesPhasesAndGlobalCooldown(helper);
    }

    /** MN-AUD-006: TARGET_AREA ScorchSpell refuses when Iron's raycast center intercepts a protected ally mid-lane. */
    @GameTest(template = "platform", timeoutTicks = 240, required = false, batch = "scorchLineOfFire")
    public static void targetAreaScorchRefusesProtectedAllyAlongSightline(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID,
                "targetAreaScorchRefusesProtectedAllyAlongSightline")) {
            return;
        }
        IronsCastingTests.targetAreaScorchRefusesProtectedAllyAlongSightline(helper);
    }

    /** MN-AUD-002 / MN-AUD-015: Brigadier school commands parse unquoted namespaced IDs and obey live commandEnabled=false. */
    @GameTest(template = "platform", timeoutTicks = 80, required = false, batch = "schoolCommandGate")
    public static void schoolCommandsAcceptUnquotedIdsAndHonorCommandEnabledToggle(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, IronsCompat.MODID,
                "schoolCommandsAcceptUnquotedIdsAndHonorCommandEnabledToggle")) {
            return;
        }
        IronsCastingTests.schoolCommandsAcceptUnquotedIdsAndHonorCommandEnabledToggle(helper);
    }
}
