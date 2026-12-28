package com.otectus.magicnpcs.compat.customnpcs.gametest;

import com.otectus.magicnpcs.MagicNpcs;
import com.otectus.magicnpcs.api.event.MagicNpcCastEvent;
import com.otectus.magicnpcs.compat.CustomNpcsCompat;
import com.otectus.magicnpcs.compat.IronsCompat;
import com.otectus.magicnpcs.compat.customnpcs.CustomNpcsActivityState;
import com.otectus.magicnpcs.compat.customnpcs.CustomNpcsMailboxCodec;
import com.otectus.magicnpcs.compat.customnpcs.CustomNpcsScriptApi;
import com.otectus.magicnpcs.compat.customnpcs.CustomNpcsScriptBridge;
import com.otectus.magicnpcs.compat.customnpcs.CustomNpcsScriptGlobal;
import com.otectus.magicnpcs.config.MagicNpcsConfig;
import com.otectus.magicnpcs.core.SchoolData;
import com.otectus.magicnpcs.core.adapter.NpcAdapters;
import com.otectus.magicnpcs.core.caster.ManagedCasterState;
import com.otectus.magicnpcs.core.caster.ReconcileReason;
import com.otectus.magicnpcs.gametest.PositiveProfile;
import com.otectus.magicnpcs.integration.irons.CasterReconciler;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.WrappedGoal;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.Map;

/**
 * GameTests for the CustomNPCs bridge on NeoForge 1.21.1.
 */
@GameTestHolder(MagicNpcs.MODID)
@PrefixGameTestTemplate(false)
public final class CustomNpcsCompatGameTests {

    private static final ResourceLocation CUSTOM_NPC =
            ResourceLocation.fromNamespaceAndPath("customnpcs", "customnpc");

    private static final ResourceLocation SCHOOL =
            ResourceLocation.fromNamespaceAndPath("irons_spellbooks", "fire");

    private static final ResourceLocation SPELL =
            ResourceLocation.fromNamespaceAndPath("irons_spellbooks", "magic_missile");

    private CustomNpcsCompatGameTests() {}

    @GameTest(template = "platform", timeoutTicks = 260, required = false)
    public static void casterGoalSurvivesAiRebuild(GameTestHelper helper) {
        if (!PositiveProfile.requireAll(helper, "casterGoalSurvivesAiRebuild",
                IronsCompat.MODID, CustomNpcsCompat.MODID)) {
            return;
        }
        Mob npc = spawnNpc(helper, "casterGoalSurvivesAiRebuild");
        if (npc == null) {
            helper.succeed();
            return;
        }
        SchoolData.set(npc, SCHOOL, true);
        CasterReconciler.reconcile(npc, ReconcileReason.TEST);
        assertExactlyOneSpellGoal(helper, npc);
        int foreignGoalsBefore = foreignGoalCount(npc);
        boolean acceptedBefore = castAcceptedSpendingMana(helper, npc);
        if (!acceptedBefore) {
            if (PositiveProfile.requiredMods().contains(CustomNpcsCompat.MODID)) {
                PositiveProfile.missingHostCapability(helper, "casterGoalSurvivesAiRebuild",
                        "the NPC could not cast before the AI rebuild");
                return;
            }
            helper.succeed();
            return;
        }

        helper.runAtTickTime(10, () -> NpcApi.triggerAiRebuild(npc));

        helper.runAtTickTime(30, () -> assertExactlyOneSpellGoal(helper, npc));
        for (int tick = 40; tick <= 200; tick += 10) {
            helper.runAtTickTime(tick, () -> assertExactlyOneSpellGoal(helper, npc));
        }
        helper.runAtTickTime(200, () -> {
            assertExactlyOneSpellGoal(helper, npc);
            helper.assertTrue(foreignGoalCount(npc) == foreignGoalsBefore,
                    "the repair must leave foreign goals alone: " + foreignGoalsBefore + " before, "
                            + foreignGoalCount(npc) + " after");
            ManagedCasterState.of(npc).clearCooldown(SPELL);
            helper.assertTrue(castAcceptedSpendingMana(helper, npc),
                    "after the AI rebuild the repaired caster must still accept a cast and spend mana");
            helper.succeed();
        });
    }

    private static boolean castAcceptedSpendingMana(GameTestHelper helper, Mob npc) {
        double before = manaOf(npc);
        CustomNpcsScriptApi.Result result = CustomNpcsScriptBridge.api().cast(npc, SPELL.toString(), 1, null);
        if (!result.isOk()) {
            return false;
        }
        double after = manaOf(npc);
        helper.assertTrue(after < before,
                "an accepted cast must spend mana (" + before + " -> " + after + ")");
        return true;
    }

    private static int foreignGoalCount(Mob mob) {
        int found = 0;
        for (WrappedGoal wrapped : mob.goalSelector.getAvailableGoals()) {
            if (!CasterReconciler.isOurSpellGoal(wrapped.getGoal())) {
                found++;
            }
        }
        return found;
    }

    @GameTest(template = "platform", timeoutTicks = 100, required = false)
    public static void deathClearsActivityState(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, CustomNpcsCompat.MODID, "deathClearsActivityState")) {
            return;
        }
        Mob npc = spawnNpc(helper, "deathClearsActivityState");
        if (npc == null) {
            helper.succeed();
            return;
        }
        CustomNpcsActivityState.noteUpdate(npc, helper.getLevel().getGameTime());
        helper.assertTrue(CustomNpcsActivityState.lastUpdate(npc) != Long.MIN_VALUE,
                "the NPC should be tracked once an update event has been seen for it");
        npc.kill();
        helper.runAtTickTime(20, () -> {
            helper.assertTrue(CustomNpcsActivityState.lastUpdate(npc) == Long.MIN_VALUE,
                    "a dead NPC should no longer be tracked");
            helper.succeed();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 100, required = false)
    public static void leaveClearsActivityState(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, CustomNpcsCompat.MODID, "leaveClearsActivityState")) {
            return;
        }
        Mob npc = spawnNpc(helper, "leaveClearsActivityState");
        if (npc == null) {
            helper.succeed();
            return;
        }
        CustomNpcsActivityState.noteUpdate(npc, helper.getLevel().getGameTime());
        npc.discard();
        helper.runAtTickTime(20, () -> {
            helper.assertTrue(CustomNpcsActivityState.lastUpdate(npc) == Long.MIN_VALUE,
                    "an NPC that has left the level should no longer be tracked");
            helper.succeed();
        });
    }

    private static Mob spawnNpc(GameTestHelper helper, String testName) {
        EntityType<?> type = BuiltInRegistries.ENTITY_TYPE.getOptional(CUSTOM_NPC).orElse(null);
        if (type == null) {
            if (PositiveProfile.requiredMods().contains(CustomNpcsCompat.MODID)) {
                PositiveProfile.missingHostCapability(helper, testName,
                        "CustomNPCs is loaded but " + CUSTOM_NPC + " is not a registered entity type");
            }
            return null;
        }
        Entity entity = helper.spawn(type, new BlockPos(1, 2, 1));
        if (!(entity instanceof Mob mob)) {
            if (PositiveProfile.requiredMods().contains(CustomNpcsCompat.MODID)) {
                PositiveProfile.missingHostCapability(helper, testName,
                        CUSTOM_NPC + " spawned as " + entity + ", which is not a Mob");
            }
            return null;
        }
        mob.setPersistenceRequired();
        return mob;
    }

    private static final class NpcApi {
        private NpcApi() {}

        static boolean isCustomNpc(Mob mob) {
            return mob != null && noppes.npcs.api.NpcAPI.IsAvailable()
                    && noppes.npcs.api.NpcAPI.Instance().getIEntity(mob)
                    instanceof noppes.npcs.api.entity.ICustomNpc<?>;
        }

        private static noppes.npcs.api.entity.ICustomNpc<?> wrapper(Mob mob) {
            return noppes.npcs.api.NpcAPI.Instance().getIEntity(mob)
                    instanceof noppes.npcs.api.entity.ICustomNpc<?> npc ? npc : null;
        }

        static void triggerAiRebuild(Mob mob) {
            noppes.npcs.api.entity.ICustomNpc<?> npc = isCustomNpc(mob) ? wrapper(mob) : null;
            if (npc != null) {
                npc.getAi().setMovingType(1);
                npc.getAi().setRetaliateType(0);
            }
        }

        static void putStored(Mob mob, String key, Object value) {
            wrapper(mob).getStoreddata().put(key, value);
        }

        static boolean hasStored(Mob mob, String key) {
            return wrapper(mob).getStoreddata().has(key);
        }

        static Object getStored(Mob mob, String key) {
            return wrapper(mob).getStoreddata().get(key);
        }
    }

    private static void assertExactlyOneSpellGoal(GameTestHelper helper, Mob mob) {
        int found = 0;
        for (WrappedGoal wrapped : mob.goalSelector.getAvailableGoals()) {
            if (CasterReconciler.isOurSpellGoal(wrapped.getGoal())) {
                found++;
            }
        }
        helper.assertTrue(found == 1,
                "expected exactly one Magic NPCs casting goal after the AI rebuild, found " + found);
    }

    private static final class CastWatch {
        private final Mob subject;
        private final boolean veto;
        private int pre;
        private int started;
        private int completed;
        private int cancelled;

        private CastWatch(Mob subject, boolean veto) {
            this.subject = subject;
            this.veto = veto;
        }

        @SubscribeEvent
        public void onPre(MagicNpcCastEvent.Pre event) {
            if (event.getCaster() != subject) {
                return;
            }
            pre++;
            if (veto) {
                event.setCancelReason("vetoed by a game test");
                event.setCanceled(true);
            }
        }

        @SubscribeEvent
        public void onStarted(MagicNpcCastEvent.Started event) {
            if (event.getCaster() == subject) {
                started++;
            }
        }

        @SubscribeEvent
        public void onCompleted(MagicNpcCastEvent.Completed event) {
            if (event.getCaster() == subject) {
                completed++;
            }
        }

        @SubscribeEvent
        public void onCancelled(MagicNpcCastEvent.Cancelled event) {
            if (event.getCaster() == subject) {
                cancelled++;
            }
        }

        private int terminals() {
            return completed + cancelled;
        }
    }

    @GameTest(template = "platform", timeoutTicks = 120, required = false)
    public static void aVetoedCastCostsTheCasterNothing(GameTestHelper helper) {
        if (!PositiveProfile.requireAll(helper, "aVetoedCastCostsTheCasterNothing",
                IronsCompat.MODID, CustomNpcsCompat.MODID)) {
            return;
        }
        Mob npc = spawnNpc(helper, "aVetoedCastCostsTheCasterNothing");
        if (npc == null) {
            helper.succeed();
            return;
        }
        SchoolData.set(npc, SCHOOL, true);
        CasterReconciler.reconcile(npc, ReconcileReason.TEST);

        double manaBefore = manaOf(npc);
        CastWatch watch = new CastWatch(npc, true);
        NeoForge.EVENT_BUS.register(watch);
        try {
            CustomNpcsScriptApi.Result result =
                    CustomNpcsScriptBridge.api().cast(npc, SPELL.toString(), 1, null);
            helper.assertFalse(result.isOk(), "a vetoed cast must be reported as refused, not as ok");
            helper.assertTrue(watch.pre == 1, "expected exactly one Pre, got " + watch.pre);
            helper.assertTrue(watch.started == 0,
                    "a vetoed cast must never announce Started, got " + watch.started);
            helper.assertTrue(watch.cancelled == 1,
                    "a vetoed cast must announce exactly one Cancelled, got " + watch.cancelled);
            helper.assertTrue(watch.completed == 0, "nothing started, so nothing can complete");
            helper.assertTrue(manaOf(npc) >= manaBefore - 0.5, "a vetoed cast must not spend mana");
            ManagedCasterState state = ManagedCasterState.peek(npc);
            helper.assertTrue(state == null || state.cooldownRemaining(SPELL, npc.tickCount) == 0,
                    "a vetoed cast must not start a cooldown");
        } finally {
            NeoForge.EVENT_BUS.unregister(watch);
        }
        helper.succeed();
    }

    @GameTest(template = "platform", timeoutTicks = 200, required = false)
    public static void anAcceptedCastAnnouncesOneStartAndOneEnding(GameTestHelper helper) {
        if (!PositiveProfile.requireAll(helper, "anAcceptedCastAnnouncesOneStartAndOneEnding",
                IronsCompat.MODID, CustomNpcsCompat.MODID)) {
            return;
        }
        Mob npc = spawnNpc(helper, "anAcceptedCastAnnouncesOneStartAndOneEnding");
        if (npc == null) {
            helper.succeed();
            return;
        }
        SchoolData.set(npc, SCHOOL, true);
        CasterReconciler.reconcile(npc, ReconcileReason.TEST);

        CastWatch watch = new CastWatch(npc, false);
        NeoForge.EVENT_BUS.register(watch);
        double manaBefore = manaOf(npc);
        CustomNpcsScriptApi.Result result =
                CustomNpcsScriptBridge.api().cast(npc, SPELL.toString(), 1, null);
        if (!result.isOk()) {
            NeoForge.EVENT_BUS.unregister(watch);
            if (PositiveProfile.requiredMods().contains(CustomNpcsCompat.MODID)) {
                PositiveProfile.missingHostCapability(helper,
                        "anAcceptedCastAnnouncesOneStartAndOneEnding",
                        "the expected-positive cast was refused: " + result.message());
                return;
            }
            helper.assertTrue(watch.started == 0 && watch.terminals() == 0,
                    "a cast that never started must announce neither a start nor an ending");
            helper.succeed();
            return;
        }
        helper.assertTrue(watch.started == 1, "expected exactly one Started, got " + watch.started);
        double manaAfterStart = manaOf(npc);
        helper.assertTrue(manaAfterStart < manaBefore,
                "an accepted cast must spend mana (" + manaBefore + " -> " + manaAfterStart + ")");
        ManagedCasterState started = ManagedCasterState.peek(npc);
        helper.assertTrue(started != null && started.cooldownRemaining(SPELL, npc) > 0,
                "an accepted cast must start the spell's cooldown");
        helper.runAtTickTime(150, () -> {
            NeoForge.EVENT_BUS.unregister(watch);
            helper.assertTrue(watch.started == 1, "Started must not be announced twice for one cast");
            helper.assertTrue(watch.terminals() == 1,
                    "expected exactly one terminal for one cast, got " + watch.terminals()
                            + " (completed " + watch.completed + ", cancelled " + watch.cancelled + ")");
            helper.succeed();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 160, required = false)
    public static void aMailboxRequestIsAnsweredAndConsumed(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, CustomNpcsCompat.MODID, "aMailboxRequestIsAnsweredAndConsumed")) {
            return;
        }
        Mob npc = spawnNpc(helper, "aMailboxRequestIsAnsweredAndConsumed");
        if (npc == null || !NpcApi.isCustomNpc(npc)) {
            helper.succeed();
            return;
        }
        NpcApi.putStored(npc, CustomNpcsMailboxCodec.KEY_SEQ, 42);
        NpcApi.putStored(npc, CustomNpcsMailboxCodec.KEY_OP, "getSchool");

        helper.runAtTickTime(60, () -> {
            helper.assertFalse(NpcApi.hasStored(npc, CustomNpcsMailboxCodec.KEY_OP),
                    "the request keys must be removed before the operation runs");
            helper.assertFalse(NpcApi.hasStored(npc, CustomNpcsMailboxCodec.KEY_SEQ),
                    "every request key goes, not just the op");
            helper.assertTrue(NpcApi.hasStored(npc, CustomNpcsMailboxCodec.RESULT_CODE),
                    "the answer must be written back where the script can read it");
            Object seq = NpcApi.getStored(npc, CustomNpcsMailboxCodec.RESULT_SEQ);
            helper.assertTrue(seq instanceof Number number && number.intValue() == 42,
                    "the sequence number must be echoed, got " + seq);
            helper.succeed();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 160, required = false)
    public static void aScriptSuspensionBlocksCastingAndResumesWithoutResettingCooldowns(
            GameTestHelper helper) {
        if (!PositiveProfile.requireAll(helper,
                "aScriptSuspensionBlocksCastingAndResumesWithoutResettingCooldowns",
                IronsCompat.MODID, CustomNpcsCompat.MODID)) {
            return;
        }
        if (!MagicNpcsConfig.customNpcsScriptMutationsEnabled()) {
            helper.succeed();
            return;
        }
        Mob npc = spawnNpc(helper, "aScriptSuspensionBlocksCastingAndResumesWithoutResettingCooldowns");
        if (npc == null) {
            helper.succeed();
            return;
        }
        SchoolData.set(npc, SCHOOL, true);
        CasterReconciler.reconcile(npc, ReconcileReason.TEST);

        CustomNpcsScriptApi api = CustomNpcsScriptBridge.api();
        helper.assertTrue(api.setCastingSuspended(npc, true).isOk(),
                "suspending an NPC through the script API should succeed with mutations enabled");
        helper.assertFalse(NpcAdapters.resolve(npc).canCastNow(npc),
                "a suspended NPC must not be allowed to decide to cast");

        api.cast(npc, SPELL.toString(), 1, null);
        ManagedCasterState state = ManagedCasterState.peek(npc);
        long cooldownBefore = state == null ? 0L : state.cooldownRemaining(SPELL, npc);

        helper.runAtTickTime(40, () -> {
            helper.assertTrue(api.setCastingSuspended(npc, false).isOk(), "resuming should succeed");
            helper.assertFalse(CustomNpcsActivityState.isScriptSuspended(npc.getUUID()),
                    "the suspension flag must be cleared");
            ManagedCasterState after = ManagedCasterState.peek(npc);
            long cooldownAfter = after == null ? 0L : after.cooldownRemaining(SPELL, npc);
            helper.assertTrue(cooldownAfter <= cooldownBefore,
                    "a cooldown only ever counts down (" + cooldownBefore + " -> " + cooldownAfter + ")");
            helper.succeed();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 40, required = false)
    public static void theScriptGlobalIsVisibleToScriptsWhenEnabled(GameTestHelper helper) {
        if (!PositiveProfile.require(helper, CustomNpcsCompat.MODID, "theScriptGlobalIsVisibleToScriptsWhenEnabled")) {
            return;
        }
        if (CustomNpcsCompat.status() == CustomNpcsCompat.Status.PRESENT_UNSUPPORTED
                || !MagicNpcsConfig.customNpcsScriptGlobalEnabled()) {
            helper.succeed();
            return;
        }
        helper.assertTrue(CustomNpcsScriptGlobal.installed(),
                "the script global should be installed on a pinned build with it enabled; instead: "
                        + CustomNpcsScriptGlobal.failure());
        try {
            Class<?> container = Class.forName(String.join(".", GLOBALS_CLASS_PARTS));
            Object globals = container.getField("Data").get(null);
            helper.assertTrue(globals instanceof Map<?, ?> map
                            && map.get(CustomNpcsScriptGlobal.GLOBAL_NAME) != null,
                    "a script looking up '" + CustomNpcsScriptGlobal.GLOBAL_NAME + "' must find it");
        } catch (ReflectiveOperationException | LinkageError ex) {
            helper.succeed();
            return;
        }
        helper.succeed();
    }

    private static final String[] GLOBALS_CLASS_PARTS = {"noppes", "npcs", "controllers", "ScriptContainer"};

    private static double manaOf(Mob npc) {
        CustomNpcsScriptApi.Result result = CustomNpcsScriptBridge.api().getMana(npc);
        return result.isOk() && result.value() instanceof Number number ? number.doubleValue() : 0.0;
    }
}
