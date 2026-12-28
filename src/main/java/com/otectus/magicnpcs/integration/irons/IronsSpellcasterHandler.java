package com.otectus.magicnpcs.integration.irons;

import com.otectus.magicnpcs.MagicNpcs;
import com.otectus.magicnpcs.api.event.MagicNpcSchoolChangedEvent;
import com.otectus.magicnpcs.config.MagicNpcsConfig;
import com.otectus.magicnpcs.core.SchoolAssignResult;
import com.otectus.magicnpcs.core.SchoolData;
import com.otectus.magicnpcs.core.adapter.NpcAdapters;
import com.otectus.magicnpcs.core.assignment.ActorPolicy;
import com.otectus.magicnpcs.core.assignment.HostPolicyHooks;
import com.otectus.magicnpcs.core.assignment.PlanResult;
import com.otectus.magicnpcs.core.caster.ManagedCasterState;
import com.otectus.magicnpcs.core.caster.ReconcileReason;
import com.otectus.magicnpcs.core.caster.ReconcileResult;
import com.otectus.magicnpcs.core.diag.CastTelemetry;
import com.otectus.magicnpcs.core.loadout.LoadoutManager;
import com.otectus.magicnpcs.core.loadout.LoadoutResolution;
import com.otectus.magicnpcs.core.loadout.SpellcasterLoadout;
import com.otectus.magicnpcs.core.persistence.FieldRecords;
import com.otectus.magicnpcs.core.runtime.ServerContext;
import io.redspace.ironsspellbooks.api.registry.AttributeRegistry;
import io.redspace.ironsspellbooks.api.registry.SchoolRegistry;
import io.redspace.ironsspellbooks.api.spells.AbstractSpell;
import io.redspace.ironsspellbooks.api.spells.SchoolType;
import io.redspace.ironsspellbooks.capabilities.magic.MagicManager;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.WrappedGoal;
import net.minecraft.world.entity.npc.Villager;
import net.minecraftforge.event.AddReloadListenerEvent;
import net.minecraftforge.event.OnDatapackSyncEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.event.entity.EntityLeaveLevelEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.living.LivingEvent;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.event.server.ServerAboutToStartEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * FORGE-bus handler driving Iron's spellcasting reconciliation, mana upkeep, and audit ticking.
 *
 * <p>Delegates indexing, coalesced priority queues, and staggered discovery to {@link ServerContext}
 * (R03, A09, A11) and snapshots durable economy state into {@link FieldRecords} (R08, A10).
 * Neutral commands, reload listeners for {@code field_lessons}/{@code resident_roles}, and School Tome
 * routing live in {@link MagicNpcs} / {@code core/training/} so standalone no-Iron's installs work fully.
 */
public class IronsSpellcasterHandler {

    static final ResourceLocation NO_PROFESSION = new ResourceLocation("minecraft", "none");

    /** Vanilla scoreboard tag stamped on any mob a player manually assigned/stopped a school on. */
    public static final String MANUAL_SCHOOL_TAG = "magicnpcs.school";

    /** Register the Iron's runtime hook on {@link HostPolicyHooks} once when Iron's integration loads. */
    static void registerHostHook() {
        HostPolicyHooks.setIronsHook(new IronsHostHookImpl());
        com.otectus.magicnpcs.core.spell.SpellManifestStore.addReloadListener(
                ManifestReconciler::invalidateReloadCaches);
    }

    @SubscribeEvent
    public void onServerAboutToStart(ServerAboutToStartEvent event) {
        ensureIronsSpellConfigReady(event.getServer());
    }

    @SubscribeEvent
    public void onServerStarted(ServerStartedEvent event) {
        ensureIronsSpellConfigReady(event.getServer());
        ManifestReconciler.runOnce();
    }

    @SubscribeEvent
    public void onServerStopped(net.minecraftforge.event.server.ServerStoppedEvent event) {
        CasterReconciler.clearClampWarnings();
        ManifestReconciler.reset();
        ManifestReconciler.invalidateReloadCaches();
    }

    @SubscribeEvent
    public void onAddReloadListener(AddReloadListenerEvent event) {
        // Report school pool composition once per reload after manifests & loadouts load.
        event.addListener(new SchoolPoolReporter());
    }

    @SubscribeEvent
    public void onDatapackSync(OnDatapackSyncEvent event) {
        if (event.getPlayer() != null) {
            return;
        }
        ensureIronsSpellConfigReady(event.getPlayerList().getServer());
        queueAllLoadedMobs(event.getPlayerList().getServer(), ReconcileReason.DATAPACK_RELOAD);
    }

    /**
     * Prime Iron's {@code SpellConfigManager} and flush {@code SpellRegistry}'s school-to-spells cache
     * before spawn chunks load (and on {@code /reload}). Iron's builds {@code SpellConfigManager.config}
     * lazily inside {@code OnDatapackSyncEvent}, which never fires at startup on dedicated servers (with
     * zero players online) or {@code GameTestServer} — leaving {@code AbstractSpell#getSchoolType()} on
     * its single global fallback school and poisoning {@code SpellRegistry.SCHOOLS_TO_SPELLS}.
     */
    public static void ensureIronsSpellConfigReady(MinecraftServer server) {
        if (server == null || server.getPlayerList() == null) {
            return;
        }
        try {
            io.redspace.ironsspellbooks.api.config.SpellConfigManager.onDatapackSync(
                    new OnDatapackSyncEvent(server.getPlayerList(), null));
            io.redspace.ironsspellbooks.api.registry.SpellRegistry.onConfigReload();
            ResolvedPlanFactory.invalidateCaches();
        } catch (RuntimeException | LinkageError ex) {
            MagicNpcs.LOGGER.warn("[magicnpcs] Could not prime Iron's SpellConfigManager: {}", ex.toString());
        }
    }

    /**
     * Queue every indexed loaded mob for reconciliation via {@link ServerContext} (never synchronous
     * full-world {@code level.getAllEntities()} iteration when the index is active, R03).
     */
    public static void queueAllLoadedMobs(MinecraftServer server, ReconcileReason reason) {
        if (server == null) {
            return;
        }
        ServerContext ctx = ServerContext.current();
        if (ctx != null && ctx.server() == server) {
            ctx.bumpCatalogEpoch();
            boolean urgent = (reason == ReconcileReason.CONFIG_RELOAD || reason == ReconcileReason.ADMIN_COMMAND);
            int queued = ctx.enqueueAllIndexed(reason, urgent);
            if (queued > 0 || MagicNpcsConfig.debugLogging()) {
                MagicNpcs.LOGGER.info("[magicnpcs] {} — queued {} indexed mob(s) for reconciliation "
                                + "(catalog generation {})",
                        reason.name().toLowerCase(Locale.ROOT), queued, LoadoutManager.generation());
            }
        }
    }

    @SubscribeEvent
    public void onAuditTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        SpellAuditRun.active().ifPresent(run -> run.tick(event.getServer()));
    }

    /** Drain bounded reconciliation queue, step detached casts, and run staggered contextual discovery. */
    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        DetachedCastDriver.tickAll();
        ServerContext ctx = ServerContext.current();
        if (ctx == null) {
            return;
        }

        // 1. Drain urgent then routine reconcile work up to general.reconcileBatchSize.
        int budget = MagicNpcsConfig.reconcileBatchSize();
        List<ServerContext.ResolvedWork> batch = ctx.pollBatch(budget);
        for (ServerContext.ResolvedWork work : batch) {
            CasterReconciler.reconcile(work.mob(), work.reason());
        }

        // 2. Staggered 100-tick discovery for villager career changes, recruit rank promotions,
        //    dynamic contextual conditions (time/weather/biome/raid), and lost owned goals (A11 / R09).
        List<Mob> due = ctx.collectDueDiscoveryMobs(MagicNpcsConfig.discoverPerTick());
        for (Mob mob : due) {
            checkPeriodicRefresh(mob, ctx);
        }
    }

    private static void checkPeriodicRefresh(Mob mob, ServerContext ctx) {
        if (!mob.isAlive() || mob.isRemoved()) {
            return;
        }
        ManagedCasterState state = ManagedCasterState.peek(mob);
        if (state != null && state.heldForTest()) {
            return;
        }

        // Repair missing/duplicate owned goals next tick (A04 / R03).
        if (state != null && state.owned().installedPlan() != null && !CasterReconciler.ownedGoalsIntact(mob)) {
            ctx.enqueue(mob, ReconcileReason.ADMIN_COMMAND, true);
            return;
        }

        // Recruit / progression rank change (A11 / R13: crossing minRankToCast refreshes prior non-caster!).
        int liveLevel = NpcAdapters.resolve(mob).level(mob);
        if (state != null && state.lastKnownAdapterLevel() >= 0 && liveLevel != state.lastKnownAdapterLevel()) {
            state.setLastKnownAdapterLevel(liveLevel);
            if (SchoolData.mode(mob) == SchoolData.Mode.AUTO && SchoolData.getSchool(mob) == null
                    && SchoolData.hasRolled(mob)) {
                SchoolData.clear(mob);
            }
            ctx.enqueue(mob, ReconcileReason.PROFESSION_CHANGE, false);
            return;
        }

        // Villager & MCA resident career / guard / village relocation change (A11 / R12).
        boolean isMca = ActorPolicy.classify(mob) == ActorPolicy.SubjectClass.MCA_RESIDENT;
        if (isMca || mob instanceof Villager) {
            ResourceLocation nowProf = currentProfession(mob);
            if (isMca && state != null && state.hasTrackedResidentSnapshot()) {
                HostPolicyHooks.McaHook mca = HostPolicyHooks.mca().orElse(null);
                int nowVillage = mca == null ? Integer.MIN_VALUE : mca.homeVillageId(mob).orElse(Integer.MIN_VALUE);
                boolean nowGuard = mca != null && mca.isGuard(mob);
                if (!java.util.Objects.equals(state.lastKnownProfession(), nowProf)
                        || state.lastKnownVillageId() != nowVillage
                        || state.lastKnownGuardState() != nowGuard) {
                    state.updateResidentSnapshot(nowProf, nowVillage, nowGuard);
                    if (!SchoolData.isManual(mob) && SchoolData.getRolledProfession(mob) != null
                            && !java.util.Objects.equals(SchoolData.getRolledProfession(mob), nowProf)) {
                        SchoolData.clear(mob);
                    }
                    ctx.enqueue(mob, ReconcileReason.PROFESSION_CHANGE, false);
                    return;
                }
            }
            ResourceLocation rolledProf = SchoolData.getRolledProfession(mob);
            if (NO_PROFESSION.equals(nowProf)) {
                // Suspend profession-scoped AUTO casting while professionless without clearing record.
                if (state != null && state.owned().installedPlan() != null
                        && SchoolData.mode(mob) == SchoolData.Mode.AUTO) {
                    ctx.enqueue(mob, ReconcileReason.PROFESSION_CHANGE, false);
                }
                return;
            }
            if (rolledProf != null && !rolledProf.equals(nowProf) && !SchoolData.isManual(mob)) {
                SchoolData.clear(mob);
                ctx.enqueue(mob, ReconcileReason.PROFESSION_CHANGE, false);
                return;
            }
            if (state == null || state.owned().installedPlan() == null) {
                ctx.enqueue(mob, ReconcileReason.PROFESSION_CHANGE, false);
                return;
            }
        }

        // Contextual loadout condition refresh (time/weather/biome/raid, A11 / R09).
        ResourceLocation type = EntityType.getKey(mob.getType());
        if (LoadoutManager.hasAnyFor(type)) {
            for (SpellcasterLoadout l : LoadoutManager.loadoutsFor(type)) {
                if (l.conditions() != null && l.conditions().hasDynamicWorldTerms()) {
                    ctx.enqueue(mob, ReconcileReason.CONFIG_RELOAD, false);
                    return;
                }
            }
        }
    }

    public static void requestReconcile(Mob mob, ReconcileReason reason) {
        if (mob == null || !(mob.level() instanceof ServerLevel)) {
            return;
        }
        ServerContext ctx = ServerContext.current();
        if (ctx != null) {
            boolean urgent = (reason == ReconcileReason.CUSTOMNPCS_AI_REBUILD
                    || reason == ReconcileReason.MANUAL_SCHOOL
                    || reason == ReconcileReason.ADMIN_COMMAND
                    || reason == ReconcileReason.EASY_NPC_OBJECTIVE
                    || reason == ReconcileReason.EASY_NPC_STATE);
            ctx.enqueue(mob, reason, urgent);
        }
    }

    public static int pendingReconciles() {
        ServerContext ctx = ServerContext.current();
        return ctx == null ? 0 : ctx.pendingCount();
    }

    @SubscribeEvent
    public void onEntityJoin(EntityJoinLevelEvent event) {
        if (event.getLevel().isClientSide() || !(event.getEntity() instanceof Mob mob)) {
            return;
        }
        com.otectus.magicnpcs.core.feedback.Telegraphs.clearStrandedGlow(mob);
        CasterReconciler.reconcile(mob, ReconcileReason.ENTITY_JOIN);
    }

    @SubscribeEvent
    public void onEntityLeave(EntityLeaveLevelEvent event) {
        if (event.getLevel().isClientSide() || !(event.getEntity() instanceof Mob mob)) {
            return;
        }
        cleanupActiveSessions(mob);
        // Snapshot live mana into durable FieldRecords before forgetting in-memory state (A10 / R08).
        ManagedCasterState state = ManagedCasterState.peek(mob);
        if (state != null) {
            IronsBridge.snapshotEconomy(mob);
        }
        com.otectus.magicnpcs.core.diag.CastTelemetry.forgetCaster(mob.getUUID());
        ManagedCasterState.forget(mob);
    }

    @SubscribeEvent
    public void onLivingDeath(LivingDeathEvent event) {
        if (event.getEntity().level().isClientSide() || !(event.getEntity() instanceof Mob mob)) {
            return;
        }
        cleanupActiveSessions(mob);
        com.otectus.magicnpcs.core.diag.CastTelemetry.forgetCaster(mob.getUUID());
    }

    private static void cleanupActiveSessions(Mob mob) {
        DetachedCastDriver.cancelFor(mob, MobCastSession.CancelReason.CASTER_UNAVAILABLE);
        NpcSpellAttackGoal goal = findSpellGoal(mob);
        if (goal != null) {
            goal.cancelForUnloadOrDeath();
        }
    }

    /**
     * Transactional manual school assignment (A02 / R02): preflights the proposed school BEFORE
     * mutating {@link SchoolData} or tags, snapshots the prior AUTO decision on first manual edit,
     * and rolls back cleanly if commit fails — never announcing an uncommitted school change!
     */
    public static SchoolAssignResult applySchool(Mob mob, ResourceLocation schoolId) {
        return applySchool(mob, schoolId, MagicNpcSchoolChangedEvent.ChangeSource.COMMAND);
    }

    public static SchoolAssignResult applySchool(Mob mob, ResourceLocation schoolId,
                                                 MagicNpcSchoolChangedEvent.ChangeSource source) {
        if (!MagicNpcsConfig.SCHOOLS_ENABLED.get()) {
            return SchoolAssignResult.SCHOOLS_DISABLED;
        }
        SchoolAssignResult framework = frameworkRefusal(mob);
        if (framework != null) {
            return framework;
        }
        ActorPolicy.EligibilityVerdict elig = ActorPolicy.checkEligibility(mob, true);
        if (!elig.allowed()) {
            return SchoolAssignResult.NO_CASTABLE_SPELLS;
        }
        SchoolType school = SchoolRegistry.getSchool(schoolId);
        if (school == null) {
            return SchoolAssignResult.UNKNOWN_SCHOOL;
        }
        if (!MagicNpcsConfig.allowedSchoolIds().contains(schoolId)) {
            return SchoolAssignResult.SCHOOL_NOT_ALLOWED;
        }

        // Preflight BEFORE any NBT write (A02 / R02)!
        PlanResult preview = ResolvedPlanFactory.previewManualSchool(mob, schoolId);
        if (!preview.hasActiveCasting()) {
            return SchoolAssignResult.NO_CASTABLE_SPELLS;
        }

        // Snapshot prior AUTO decision before first manual mutation (§7 R02).
        captureSuspendedAutoBeforeManual(mob);
        String prevRaw = SchoolData.getRaw(mob);
        boolean prevManual = SchoolData.isManual(mob);
        boolean hadTag = mob.getTags().contains(MANUAL_SCHOOL_TAG);

        // Reset any prior foreign attribute conflict after fresh explicit authorization (§7 R03).
        ManagedCasterState peeked = ManagedCasterState.peek(mob);
        if (peeked != null) {
            peeked.owned().resetForeignAttributeConflicts();
        }

        // Commit tag + school, then reconcile. If reconcile fails, restore prior state silently!
        mob.addTag(MANUAL_SCHOOL_TAG);
        SchoolData.set(mob, schoolId, true, source);
        ReconcileResult result = CasterReconciler.reconcile(mob, ReconcileReason.MANUAL_SCHOOL);
        if (!result.casterInstalled()) {
            restorePriorSchoolData(mob, prevRaw, prevManual, hadTag);
            CasterReconciler.reconcile(mob, ReconcileReason.MANUAL_SCHOOL);
            return SchoolAssignResult.NO_CASTABLE_SPELLS;
        }
        recordMcaIntentBackup(mob, "MANUAL_SCHOOL", schoolId, preview.plan().sourceId());
        return SchoolAssignResult.OK;
    }

    public static void clearSchool(Mob mob) {
        clearSchool(mob, MagicNpcSchoolChangedEvent.ChangeSource.COMMAND);
    }

    public static SchoolAssignResult frameworkRefusal(Mob mob) {
        com.otectus.magicnpcs.core.caster.FrameworkEligibility.Verdict verdict =
                com.otectus.magicnpcs.core.caster.FrameworkEligibility.check(mob);
        if (verdict.allowed()) {
            return null;
        }
        return switch (verdict.decision()) {
            case UNSUPPORTED_FRAMEWORK -> SchoolAssignResult.UNSUPPORTED_NPC_FRAMEWORK;
            case FRAMEWORK_DISABLED -> SchoolAssignResult.NPC_FRAMEWORK_DISABLED;
            default -> SchoolAssignResult.NPC_FRAMEWORK_UNAVAILABLE;
        };
    }

    public static void clearSchool(Mob mob, MagicNpcSchoolChangedEvent.ChangeSource source) {
        if (frameworkRefusal(mob) != null || !ActorPolicy.checkEligibility(mob, false).allowed()) {
            return;
        }
        captureSuspendedAutoBeforeManual(mob);
        mob.addTag(MANUAL_SCHOOL_TAG);
        SchoolData.markNonCaster(mob, true, source);
        CasterReconciler.removeSelfDefense(mob);
        CasterReconciler.reconcile(mob, ReconcileReason.MANUAL_SCHOOL);
        recordMcaIntentBackup(mob, "MANUAL_DISABLED", null, null);
    }

    public static void resetSchoolToAuto(Mob mob) {
        resetSchoolToAuto(mob, MagicNpcSchoolChangedEvent.ChangeSource.COMMAND);
    }

    /**
     * Return a mob to AUTO, restoring its previously saved AUTO decision when its profession still
     * matches (§7 R02 / A20).
     */
    public static void resetSchoolToAuto(Mob mob, MagicNpcSchoolChangedEvent.ChangeSource source) {
        if (frameworkRefusal(mob) != null || !ActorPolicy.checkEligibility(mob, false).allowed()) {
            return;
        }
        SchoolData.returnToAuto(mob, source);
        mob.removeTag(MANUAL_SCHOOL_TAG);

        // Restore valid suspended AUTO decision if saved for the current profession.
        if (mob.level() instanceof ServerLevel sl) {
            FieldRecords records = FieldRecords.get(sl);
            if (records != null) {
                FieldRecords.ActorRecord ar = records.peekActor(mob.getUUID());
                if (ar != null && ar.hasSuspendedAutoDecision()) {
                    ResourceLocation curProf = currentProfession(mob);
                    if (ar.suspendedAutoProfession() == null
                            || ar.suspendedAutoProfession().equals(curProf)) {
                        if (ar.suspendedAutoSchool() != null) {
                            SchoolData.set(mob, ar.suspendedAutoSchool(), false,
                                    MagicNpcSchoolChangedEvent.ChangeSource.RETURN_TO_AUTO);
                        } else if (ar.suspendedAutoNonCaster()) {
                            SchoolData.markNonCaster(mob, false,
                                    MagicNpcSchoolChangedEvent.ChangeSource.RETURN_TO_AUTO);
                        }
                    }
                    ar.clearSuspendedAuto();
                    records.markModified();
                }
            }
        }
        CasterReconciler.reconcile(mob, ReconcileReason.MANUAL_SCHOOL);
        recordMcaIntentBackup(mob, "AUTO", SchoolData.getSchool(mob), null);
    }

    private static void captureSuspendedAutoBeforeManual(Mob mob) {
        if (SchoolData.mode(mob) != SchoolData.Mode.AUTO || !(mob.level() instanceof ServerLevel sl)) {
            return;
        }
        FieldRecords records = FieldRecords.get(sl);
        if (records == null || records.isReadOnly()) {
            return;
        }
        ResourceLocation curSchool = SchoolData.getSchool(mob);
        boolean wasNonCaster = curSchool == null && SchoolData.hasRolled(mob);
        if (curSchool != null || wasNonCaster) {
            FieldRecords.ActorRecord ar = records.getOrCreateActor(
                    mob.getUUID(), CasterReconciler.domainOf(mob), sl.getSeed(), ManagedCasterState.gameTime(mob));
            ar.saveSuspendedAuto(curSchool, wasNonCaster, currentProfession(mob));
            records.markModified();
        }
    }

    private static void restorePriorSchoolData(Mob mob, String prevRaw, boolean prevManual, boolean hadTag) {
        if (prevRaw == null) {
            SchoolData.clear(mob, MagicNpcSchoolChangedEvent.ChangeSource.RETURN_TO_AUTO);
        } else if (SchoolData.NONE.equals(prevRaw)) {
            SchoolData.markNonCaster(mob, prevManual, MagicNpcSchoolChangedEvent.ChangeSource.RETURN_TO_AUTO);
        } else {
            ResourceLocation id = ResourceLocation.tryParse(prevRaw);
            if (id != null) {
                SchoolData.set(mob, id, prevManual, MagicNpcSchoolChangedEvent.ChangeSource.RETURN_TO_AUTO);
            }
        }
        if (!hadTag) {
            mob.removeTag(MANUAL_SCHOOL_TAG);
        }
    }

    private static void recordMcaIntentBackup(Mob mob, String mode, ResourceLocation school, ResourceLocation source) {
        if (ActorPolicy.classify(mob) != ActorPolicy.SubjectClass.MCA_RESIDENT
                || !(mob.level() instanceof ServerLevel sl)) {
            return;
        }
        FieldRecords records = FieldRecords.get(sl);
        if (records != null && !records.isReadOnly()) {
            FieldRecords.ActorRecord ar = records.getOrCreateActor(
                    mob.getUUID(), "mca", sl.getSeed(), ManagedCasterState.gameTime(mob));
            ar.setMcaIntentBackup(mode, school, source);
            records.markModified();
        }
    }

    @SubscribeEvent
    public void onLivingTick(LivingEvent.LivingTickEvent event) {
        if (event.getEntity().level().isClientSide()
                || !(event.getEntity() instanceof Mob mob)
                || !MagicNpcsConfig.spellcastingEnabled()) {
            return;
        }
        // Fast path: non-managed mobs have no Magic NPCs state or casting goal (0.9.4 A3).
        ManagedCasterState peeked = ManagedCasterState.peek(mob);
        if (peeked == null) {
            return;
        }
        // Track horizontal stillness for clear_shot (velocity^2 <= 0.0025 for 4 consecutive ticks, §6 R07).
        var delta = mob.getDeltaMovement();
        peeked.updateStationary(delta.x * delta.x + delta.z * delta.z);
        if (mob.tickCount % MagicManager.MANA_REGEN_TICKS != 0) {
            return;
        }
        Goal cachedGoal = peeked.owned().ownedCastGoal();
        NpcSpellAttackGoal goal;
        if (cachedGoal instanceof NpcSpellAttackGoal ownedGoal) {
            goal = ownedGoal;
        } else {
            CastTelemetry.recordLivingTickGoalScan();
            goal = CasterReconciler.findSpellGoal(mob);
        }
        if (goal == null) {
            return;
        }
        rescaleMaxMana(mob, goal.loadout().maxMana());
        if (IronsBridge.tickRegen(mob)) {
            IronsBridge.snapshotEconomy(mob);
        }
    }

    static ResourceLocation professionOf(Villager villager) {
        return BuiltInRegistries.VILLAGER_PROFESSION.getKey(villager.getVillagerData().getProfession());
    }

    private static ResourceLocation currentProfession(Mob mob) {
        if (ActorPolicy.classify(mob) == ActorPolicy.SubjectClass.MCA_RESIDENT) {
            return HostPolicyHooks.mca().map(h -> h.professionId(mob)).orElse(null);
        }
        return mob instanceof Villager v ? professionOf(v) : null;
    }

    static void recordResidentSnapshot(Mob mob, ManagedCasterState state) {
        if (mob == null || state == null) {
            return;
        }
        if (ActorPolicy.classify(mob) == ActorPolicy.SubjectClass.MCA_RESIDENT) {
            HostPolicyHooks.McaHook mca = HostPolicyHooks.mca().orElse(null);
            ResourceLocation prof = mca == null ? null : mca.professionId(mob);
            int vid = mca == null ? Integer.MIN_VALUE : mca.homeVillageId(mob).orElse(Integer.MIN_VALUE);
            boolean guard = mca != null && mca.isGuard(mob);
            state.updateResidentSnapshot(prof, vid, guard);
        } else if (mob instanceof Villager v) {
            state.updateResidentSnapshot(professionOf(v), Integer.MIN_VALUE, false);
        }
    }

    static boolean professionChanged(Mob mob) {
        if (mob == null) {
            return false;
        }
        ResourceLocation now = currentProfession(mob);
        if (now == null || NO_PROFESSION.equals(now)) {
            return false;
        }
        ResourceLocation rolledFor = SchoolData.getRolledProfession(mob);
        return rolledFor != null && !rolledFor.equals(now);
    }

    private static void rescaleMaxMana(Mob mob, double baseMana) {
        AttributeInstance maxMana = mob.getAttribute(AttributeRegistry.MAX_MANA.get());
        if (maxMana == null) {
            return;
        }
        double desired = CasterReconciler.desiredMaxMana(mob, baseMana);
        if (Math.abs(maxMana.getBaseValue() - desired) > 0.5) {
            ManagedCasterState state = ManagedCasterState.peek(mob);
            if (state != null && !state.owned().tryClaimMaxManaWrite(maxMana.getBaseValue(), desired)) {
                return; // respect foreign owner modification
            }
            maxMana.setBaseValue(desired);
            if (state != null) {
                state.owned().recordActualMaxManaBase(maxMana.getBaseValue());
            }
            IronsBridge.clampMana(mob, maxMana.getValue());
            IronsBridge.snapshotEconomy(mob);
        }
    }

    // --- public & test helpers -------------------------------------------------------------------

    public static List<com.otectus.magicnpcs.core.diag.SchoolPoolReport> schoolPools(ResourceLocation only) {
        if (only == null) {
            return SchoolSpellPool.reportAll();
        }
        SchoolType school = SchoolRegistry.getSchool(only);
        return school == null ? List.of() : List.of(SchoolSpellPool.report(school));
    }

    public static boolean schoolIsUsable(Mob mob, ResourceLocation schoolId) {
        return ResolvedPlanFactory.previewManualSchool(mob, schoolId).hasActiveCasting();
    }

    public static LoadoutResolution peekLoadout(Mob mob) {
        return LoadoutManager.peek(mob);
    }

    static ResourceLocation rollSchoolForTest(Mob mob) {
        PlanResult plan = ResolvedPlanFactory.planForCommit(mob);
        return plan.plan() == null ? null : plan.plan().schoolId();
    }

    static void reinjectForTest(Mob mob) {
        CasterReconciler.removeSpellGoals(mob);
        ManagedCasterState.forget(mob);
        CasterReconciler.reconcile(mob, ReconcileReason.TEST);
    }

    public static NpcSpellAttackGoal findSpellGoal(Mob mob) {
        return CasterReconciler.findSpellGoal(mob);
    }

    public static WrappedGoal findWrappedSpellGoal(Mob mob) {
        return CasterReconciler.findWrappedSpellGoal(mob);
    }

    public static boolean isOurSpellGoal(Goal goal) {
        return CasterReconciler.isOurSpellGoal(goal);
    }

    static SpellcasterLoadout schoolLoadoutFor(Mob mob, ResourceLocation schoolId) {
        return CasterReconciler.schoolLoadoutFor(mob, schoolId);
    }

    // --- Neutral HostPolicyHooks.IronsHook implementation ----------------------------------------

    private static final class IronsHostHookImpl implements HostPolicyHooks.IronsHook {
        @Override
        public boolean isLoaded() { return true; }

        @Override
        public boolean isNativeMagicEntity(Entity entity) {
            return IronsBridge.isNativeMagicEntity(entity);
        }

        @Override
        public boolean hasManaAttributes(Mob mob) {
            return mob.getAttribute(AttributeRegistry.MAX_MANA.get()) != null
                    && mob.getAttribute(AttributeRegistry.MANA_REGEN.get()) != null;
        }

        @Override
        public double currentMana(Mob mob) {
            return IronsBridge.currentMana(mob);
        }

        @Override
        public double maxMana(Mob mob) {
            AttributeInstance inst = mob.getAttribute(AttributeRegistry.MAX_MANA.get());
            return inst == null ? 0.0D : inst.getValue();
        }

        @Override
        public boolean isCasting(Mob mob) {
            return io.redspace.ironsspellbooks.api.magic.MagicData.getPlayerMagicData(mob).isCasting();
        }

        @Override
        public boolean holdsSpellFocus(Mob mob) {
            return IronsBridge.holdsSpellFocus(mob);
        }

        @Override
        public boolean holdsSchoolFocus(Mob mob, ResourceLocation schoolId) {
            return IronsBridge.holdsSchoolFocus(mob, schoolId);
        }

        @Override
        public boolean isSpellRegistered(ResourceLocation id) {
            return id != null && IronsBridge.getSpell(id) != null;
        }

        @Override
        public boolean isSpellAllowedAndCastable(ResourceLocation id) {
            AbstractSpell spell = id == null ? null : IronsBridge.getSpell(id);
            return spell != null && spell.isEnabled() && IronsBridge.isAllowedSpell(spell)
                    && SpellCompat.castableByMob(spell);
        }

        @Override
        public ResourceLocation canonicalSpellId(ResourceLocation id) {
            return IronsBridge.canonicalId(id);
        }

        @Override
        public List<ResourceLocation> compatibleSchoolsForSpell(Mob mob, ResourceLocation spellId) {
            List<ResourceLocation> out = new ArrayList<>();
            ResourceLocation canonical = IronsBridge.canonicalId(spellId);
            for (ResourceLocation sid : MagicNpcsConfig.allowedSchoolIds()) {
                SchoolType school = SchoolRegistry.getSchool(sid);
                if (school != null && SchoolSpellPool.schoolContainsSpell(school, canonical)) {
                    PlanResult preview = ResolvedPlanFactory.previewManualSchool(mob, sid);
                    if (preview.hasActiveCasting()) {
                        out.add(sid);
                    }
                }
            }
            return out;
        }

        @Override
        public List<String> previewSchoolSpells(Mob mob, ResourceLocation schoolId, int limit) {
            PlanResult preview = ResolvedPlanFactory.previewManualSchool(mob, schoolId);
            if (!preview.hasActiveCasting()) {
                return List.of();
            }
            List<String> names = new ArrayList<>();
            for (var sig : preview.plan().effectiveSpells()) {
                if (names.size() >= limit) break;
                AbstractSpell s = IronsBridge.getSpell(sig.canonicalSpellId());
                names.add(s != null ? s.getDisplayName(null).getString() : sig.canonicalSpellId().getPath());
            }
            return names;
        }

        @Override
        public boolean isSchoolUsable(Mob mob, ResourceLocation schoolId) {
            return ResolvedPlanFactory.previewManualSchool(mob, schoolId).hasActiveCasting();
        }

        @Override
        public Set<ResourceLocation> effectiveInstalledSpells(Mob mob) {
            Set<ResourceLocation> out = new LinkedHashSet<>();
            NpcSpellAttackGoal goal = CasterReconciler.findSpellGoal(mob);
            if (goal != null) {
                for (var entry : goal.castableEntries()) {
                    out.add(IronsBridge.canonicalId(entry.spell()));
                }
            }
            return out;
        }

        @Override
        public boolean canSubstituteLessonSpellInCurrentSchool(Mob mob, ResourceLocation spellId) {
            if (mob == null || spellId == null || !MagicNpcsConfig.SCHOOLS_ENABLED.get()) {
                return false;
            }
            PlanResult current = ResolvedPlanFactory.preview(mob);
            if (!current.hasActiveCasting() || current.plan() == null) {
                return false;
            }
            var kind = current.plan().sourceKind();
            if (kind != com.otectus.magicnpcs.core.assignment.AssignmentPlan.SourceKind.MANUAL_SCHOOL
                    && kind != com.otectus.magicnpcs.core.assignment.AssignmentPlan.SourceKind.AUTO_SCHOOL) {
                return false; // Authored/built-in/resident loadouts require the spell already present (§6 R07).
            }
            ResourceLocation schoolId = current.plan().schoolId();
            SchoolType school = schoolId == null ? null : SchoolRegistry.getSchool(schoolId);
            if (school == null) {
                return false;
            }
            ResourceLocation canonical = IronsBridge.canonicalId(spellId);
            SchoolSpellPool.BuiltSchool built = SchoolSpellPool.buildDetailed(school, mob, canonical);
            if (built == null) {
                return false;
            }
            for (var entry : built.loadout().spells()) {
                if (canonical.equals(IronsBridge.canonicalId(entry.spell()))) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public boolean applyManualSchool(Mob mob, ResourceLocation schoolId,
                                         MagicNpcSchoolChangedEvent.ChangeSource source) {
            return applySchool(mob, schoolId, source).ok();
        }

        @Override
        public void stopManualCasting(Mob mob, MagicNpcSchoolChangedEvent.ChangeSource source) {
            clearSchool(mob, source);
        }

        @Override
        public void returnToAuto(Mob mob, MagicNpcSchoolChangedEvent.ChangeSource source) {
            resetSchoolToAuto(mob, source);
        }

        @Override
        public void reconcileNow(Mob mob, ReconcileReason reason) {
            CasterReconciler.reconcile(mob, reason);
        }

        @Override
        public void snapshotEconomy(Mob mob) {
            IronsBridge.snapshotEconomy(mob);
        }
    }
}
