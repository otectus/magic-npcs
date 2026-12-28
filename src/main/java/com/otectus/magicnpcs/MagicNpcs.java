package com.otectus.magicnpcs;

import com.otectus.magicnpcs.command.MagicNpcsCommands;
import com.otectus.magicnpcs.compat.BridgeStatus;
import com.otectus.magicnpcs.compat.CustomNpcsCompat;
import com.otectus.magicnpcs.compat.EasyNpcCompat;
import com.otectus.magicnpcs.compat.IronsCompat;
import com.otectus.magicnpcs.compat.RecruitsCompat;
import com.otectus.magicnpcs.compat.generic.OwnableTeamAdapter;
import com.otectus.magicnpcs.compat.generic.RaidAllyAdapter;
import com.otectus.magicnpcs.compat.generic.SittingPetAdapter;
import com.otectus.magicnpcs.compat.activities.ActivitiesBridge;
import com.otectus.magicnpcs.compat.crime.CrimeBridge;
import com.otectus.magicnpcs.compat.easynpc.EasyNpcIntegration;
import com.otectus.magicnpcs.compat.kingdoms.KingdomsBridge;
import com.otectus.magicnpcs.compat.mca.McaIntegration;
import com.otectus.magicnpcs.compat.mobcompat.MobCompatBridge;
import com.otectus.magicnpcs.compat.recruits.RecruitsIntegration;
import com.otectus.magicnpcs.config.MagicNpcsConfig;
import com.otectus.magicnpcs.core.adapter.NpcAdapters;
import com.otectus.magicnpcs.core.caster.ManagedCasterState;
import com.otectus.magicnpcs.core.caster.NpcActivityMarkers;
import com.otectus.magicnpcs.core.caster.ReconcileReason;
import com.otectus.magicnpcs.core.diag.CastTelemetry;
import com.otectus.magicnpcs.core.loadout.LoadoutManager;
import com.otectus.magicnpcs.core.persistence.FieldRecords;
import com.otectus.magicnpcs.core.runtime.ServerContext;
import com.otectus.magicnpcs.core.spell.SpellManifestLoader;
import com.otectus.magicnpcs.core.training.FieldCareService;
import com.otectus.magicnpcs.core.training.InstructionService;
import com.otectus.magicnpcs.core.training.ObservationService;
import com.otectus.magicnpcs.core.training.RecipientEligibility;
import com.otectus.magicnpcs.core.training.TomeService;
import com.otectus.magicnpcs.core.training.TrainingReloadListener;
import com.otectus.magicnpcs.integration.irons.IronsIntegration;
import com.otectus.magicnpcs.network.TomeChannel;
import com.otectus.magicnpcs.registry.MagicNpcsItems;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.AddReloadListenerEvent;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.event.entity.EntityLeaveLevelEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.event.level.LevelEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.event.config.ModConfigEvent;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.event.lifecycle.FMLLoadCompleteEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Magic NPCs — lets NPC mobs cast Iron's Spells 'n Spellbooks spells.
 *
 * <p>Registers the mod-event-bus lifecycle listeners and the Forge event bus, and reports what it found
 * at startup. All spellcasting features are gated behind {@link IronsCompat#isLoaded()} so the mod
 * loads cleanly when Iron's is absent.
 */
@Mod(MagicNpcs.MODID)
public class MagicNpcs {
    public static final String MODID = "magicnpcs";
    public static final Logger LOGGER = LoggerFactory.getLogger(MagicNpcs.class);

    /**
     * The Iron's versions this build's mob-cast manifest was actually verified against. A version
     * outside this range still loads — {@code mods.toml} admits a wider range so a point release does
     * not lock people out — but it is reported at startup, because "we have not checked this build"
     * needs to be visible somewhere other than a changelog (audit "Version contract").
     */
    public static final String IRONS_VERIFIED_RANGE = "1.20.1-3.15.x … 1.20.1-3.16.x";

    public MagicNpcs() {
        IEventBus modEventBus = FMLJavaModLoadingContext.get().getModEventBus();
        modEventBus.addListener(this::commonSetup);
        modEventBus.addListener(this::loadComplete);
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> modEventBus.addListener(this::clientSetup));

        // Server config — per-world gameplay balance; auto-syncs to clients on login.
        ModLoadingContext.get().registerConfig(ModConfig.Type.SERVER, MagicNpcsConfig.SPEC, "magicnpcs-server.toml");
        // Common config — installation-level facts ([compat] toggles, debugLogging) in config/, so a
        // modpack author sets them once instead of per world (ADR 0004).
        ModLoadingContext.get().registerConfig(ModConfig.Type.COMMON, MagicNpcsConfig.COMMON_SPEC, "magicnpcs-common.toml");
        // Client config — presentation and accessibility preferences (never govern server outcomes).
        ModLoadingContext.get().registerConfig(ModConfig.Type.CLIENT, MagicNpcsConfig.CLIENT_SPEC, "magicnpcs-client.toml");
        modEventBus.addListener(this::onConfigLoad);
        modEventBus.addListener(this::onConfigReload);

        // Items (School Tome) — vanilla-only registration; the item's effect is Iron's-gated at use time.
        MagicNpcsItems.init(modEventBus);

        MinecraftForge.EVENT_BUS.register(this);
        // Neutral School Tome interaction & session lifecycle registered ONCE (R06).
        MinecraftForge.EVENT_BUS.register(TomeService.class);

        // Generic safety adapters — vanilla-only (no mod imports), so they are safe to register always.
        // Since 0.6.2 every applicable adapter contributes rather than the highest-priority one winning
        // outright, so a mod-specific adapter can no longer displace any of these (audit TGT-001).
        NpcAdapters.register(new OwnableTeamAdapter());
        NpcAdapters.register(new RaidAllyAdapter());
        NpcAdapters.register(new SittingPetAdapter());

        // Iron's-touching code is referenced ONLY inside this guard so it never classloads when Iron's
        // Spellbooks is absent.
        if (IronsCompat.isLoaded()) {
            IronsIntegration.init(modEventBus);
        }

        // Dedicated MCA Reborn 7.7.6+1.20.1 integration (priority 120, before generic fallbacks).
        McaIntegration.init();

        // Companion Runecraft ecosystem bridges (P0 safety: Mob Compatibility, Crime; P1: Kingdoms, Activities).
        MobCompatBridge.init();
        CrimeBridge.init();
        KingdomsBridge.init();
        ActivitiesBridge.init();

        // Recruits adapter registers independently of Iron's: harmless if Iron's is absent (nothing
        // consults it), active when both are present.
        if (RecruitsCompat.isLoaded()) {
            RecruitsIntegration.init();
        }

        // Easy NPC likewise registers independently of Iron's. Its adapter is always active once the
        // mod is present, because owner/faction protection must not depend on a feature toggle; the
        // [easynpc] toggle governs casting, not safety.
        if (EasyNpcCompat.isLoaded()) {
            EasyNpcIntegration.init();
        }

        // CustomNPCs is reached only through a neutral facade: unlike the other two, an unsupported
        // build of it is a link error rather than an absent class, so the guard has to survive being
        // wrong about the API shape. Everything typed lives behind a reflective hop inside init().
        CustomNpcsCompat.init(modEventBus);
    }

    /**
     * Warn about config keys still set in their pre-0.6.0 (server-side) location once the specs are
     * loaded. Fires for both specs; the check itself is guarded, so an early call is harmless.
     */
    private void onConfigLoad(final ModConfigEvent.Loading event) {
        if (event.getConfig().getSpec() == MagicNpcsConfig.SPEC) {
            MagicNpcsConfig.invalidateCaches();
            MagicNpcsConfig.warnOnLegacyKeys();
            refreshAllBridgeStatuses();
        } else if (event.getConfig().getSpec() == MagicNpcsConfig.COMMON_SPEC) {
            MagicNpcsConfig.invalidateCaches();
            refreshAllBridgeStatuses();
            DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () ->
                    com.otectus.magicnpcs.client.compat.conversations.ConversationsClientBridge.refreshStatus());
        }
    }

    /**
     * Reconcile every loaded mob when the server config is reloaded.
     *
     * <p>0.6.1 read the master switch when injecting a goal and in the mana tick, but an
     * already-installed goal never consulted it again — so turning {@code enableSpellcasting} off left
     * every existing caster casting until its chunk reloaded (audit CFG-001). The goal now checks the
     * switch on every decision <em>and</em> a config reload reconciles the world, which is the defence
     * in depth the audit asks for: the delayed queue must not be the only thing stopping a cast.
     */
    private void onConfigReload(final ModConfigEvent.Reloading event) {
        if (event.getConfig().getSpec() == MagicNpcsConfig.COMMON_SPEC) {
            MagicNpcsConfig.invalidateCaches();
            refreshAllBridgeStatuses();
            DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () ->
                    com.otectus.magicnpcs.client.compat.conversations.ConversationsClientBridge.refreshStatus());
            net.minecraft.server.MinecraftServer srv = net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
            if (srv != null && srv.isRunning() && !srv.isStopped()) {
                srv.execute(() -> {
                    if (!srv.isRunning() || srv.isStopped()) {
                        return;
                    }
                    TomeChannel.syncFeaturesToAll(srv);
                    TomeService.invalidateAllContextsOnReload();
                    if (IronsCompat.isLoaded()) {
                        com.otectus.magicnpcs.integration.irons.IronsSpellcasterHandler
                                .queueAllLoadedMobs(srv, ReconcileReason.CONFIG_RELOAD);
                    }
                });
            }
            return;
        }
        if (event.getConfig().getSpec() != MagicNpcsConfig.SPEC) {
            return;
        }
        // The parsed views of the list settings (trusted namespaces, capability overrides) are cached
        // per config load, so they have to be dropped here or a corrected override never takes effect.
        MagicNpcsConfig.invalidateCaches();
        refreshAllBridgeStatuses();
        net.minecraft.server.MinecraftServer server = net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
        if (server != null && server.isRunning() && !server.isStopped()) {
            server.execute(() -> {
                if (!server.isRunning() || server.isStopped()) {
                    return;
                }
                TomeChannel.syncFeaturesToAll(server);
                TomeService.invalidateAllContextsOnReload();
                if (IronsCompat.isLoaded()) {
                    com.otectus.magicnpcs.integration.irons.IronsSpellcasterHandler
                            .queueAllLoadedMobs(server, ReconcileReason.CONFIG_RELOAD);
                }
            });
        }
    }

    private static void refreshAllBridgeStatuses() {
        McaIntegration.refreshConfigStatus();
        MobCompatBridge.refreshStatus();
        CrimeBridge.refreshStatus();
        KingdomsBridge.refreshStatus();
        ActivitiesBridge.refreshStatus();
        if (RecruitsCompat.isLoaded()) {
            RecruitsIntegration.refreshStatus();
        }
        if (EasyNpcCompat.isLoaded()) {
            EasyNpcIntegration.refreshStatus();
        }
        CustomNpcsCompat.refreshStatus();
    }

    private void loadComplete(final FMLLoadCompleteEvent event) {
        event.enqueueWork(ActivitiesBridge::tryRegisterProvider);
    }

    private void clientSetup(final FMLClientSetupEvent event) {
        event.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () ->
                com.otectus.magicnpcs.client.compat.conversations.ConversationsClientBridge::registerOnClient));
    }

    private void commonSetup(final FMLCommonSetupEvent event) {
        TomeChannel.register();
        logProvenance();
        if (!IronsCompat.isLoaded()) {
            LOGGER.info("Iron's Spellbooks not detected — Magic NPCs spellcasting is disabled; field care and Tome remain active.");
            return;
        }
        LOGGER.info("Magic NPCs common setup complete; Iron's Spellbooks integration active.");
    }

    /**
     * One startup line naming this build and everything it depends on.
     *
     * <p>The 0.6.1 investigation could not tell which source produced the shipped binary, because the
     * jar said nothing about itself beyond a version string that disagreed with the repository (audit
     * REL-001). The build stamps the git commit and build time into the manifest; this prints them
     * alongside the detected dependency versions, so a log excerpt is enough to identify a build.
     */
    private void logProvenance() {
        Package pkg = MagicNpcs.class.getPackage();
        String version = ModList.get().getModContainerById(MODID)
                .map(c -> c.getModInfo().getVersion().toString()).orElse("unknown");
        String build = pkg == null || pkg.getImplementationVersion() == null
                ? "unknown build" : pkg.getImplementationVersion();
        LOGGER.info("Magic NPCs {} ({}) | Iron's Spellbooks: {} | MCA Reborn: {} | Villager Recruits: {} | "
                        + "Easy NPC: {} (config UI: {}) | verified against {}",
                version, build, dependencyVersion("irons_spellbooks"), dependencyVersion("mca"),
                dependencyVersion("recruits"),
                dependencyVersion("easy_npc"), dependencyVersion("easy_npc_config_ui"),
                IRONS_VERIFIED_RANGE);
        StringBuilder bridges = new StringBuilder();
        for (BridgeStatus bs : BridgeStatus.all().values()) {
            if (bs.state() != BridgeStatus.State.ABSENT) {
                if (bridges.length() > 0) bridges.append(" | ");
                bridges.append(bs.describe());
            }
        }
        if (bridges.length() > 0) {
            LOGGER.info("Magic NPCs active/detected bridges: {}", bridges);
        }
        LOGGER.info("Config: <world>/serverconfig/magicnpcs-server.toml (per world) and "
                + "config/magicnpcs-common.toml (all worlds). Run {} in game.",
                IronsCompat.isLoaded() ? "/magicnpcs config" : "/magicnpcs training stats");
    }

    private static String dependencyVersion(String modId) {
        return ModList.get().getModContainerById(modId)
                .map(c -> c.getModInfo().getVersion().toString())
                .orElse("absent");
    }

    /**
     * Release the detached driver's teardown guard for the world that is starting.
     *
     * <p>The guard is what stops a shutdown callback registering a cast into a dying world. It has to
     * be per server lifetime rather than per JVM: an integrated client stops and starts a server every
     * time a player leaves one world and opens another, and a latched guard would leave the second
     * world without detached casting for no reason a player could see.
     */
    @SubscribeEvent
    public void onServerStarted(ServerStartedEvent event) {
        if (IronsCompat.isLoaded()) {
            com.otectus.magicnpcs.integration.irons.DetachedCastDriver.armForNewServer();
        }
    }

    @SubscribeEvent
    public void onAddReloadListener(AddReloadListenerEvent event) {
        // Registered unconditionally so field-only installs load manifests, loadouts, lessons & roles.
        event.addListener(new SpellManifestLoader());
        event.addListener(new LoadoutManager());
        event.addListener(new TrainingReloadListener());
    }

    @SubscribeEvent
    public void onDatapackReloadNeutral(net.minecraftforge.event.OnDatapackSyncEvent event) {
        if (event.getPlayer() == null) {
            TomeService.invalidateAllContextsOnReload();
        }
    }

    @SubscribeEvent
    public void onLivingHurtNeutral(LivingHurtEvent event) {
        LivingEntity victim = event.getEntity();
        if (victim.level().isClientSide()) {
            return;
        }
        ServerContext ctx = ServerContext.current();
        if (ctx == null) {
            return;
        }
        long now = ctx.overworldGameTime();
        ctx.recordLivingDamage(victim.getUUID(), now);
        // Track recent living attacker even without Iron's (used by MCA rescue mood disqualification).
        if (victim instanceof Mob mob) {
            Entity src = event.getSource() == null ? null : event.getSource().getEntity();
            if (src instanceof LivingEntity attacker) {
                boolean fromPlayer = attacker instanceof net.minecraft.world.entity.player.Player;
                ManagedCasterState.of(mob).recordRecentAttacker(attacker.getUUID(), now, fromPlayer);
            }
        }
    }

    @SubscribeEvent
    public void onRegisterCommands(RegisterCommandsEvent event) {
        // Registered unconditionally so /magicnpcs training and diagnostics work without Iron's.
        MagicNpcsCommands.register(event.getDispatcher());
    }

    @SubscribeEvent
    public void onMobJoinIndex(EntityJoinLevelEvent event) {
        if (event.getLevel() instanceof ServerLevel sl && event.getEntity() instanceof Mob mob) {
            ServerContext ctx = ServerContext.current();
            if (ctx != null) {
                ctx.onMobJoin(sl, mob);
            }
        }
    }

    @SubscribeEvent
    public void onMobLeaveIndex(EntityLeaveLevelEvent event) {
        if (event.getLevel() instanceof ServerLevel sl && event.getEntity() instanceof Mob mob) {
            ServerContext ctx = ServerContext.current();
            if (ctx != null) {
                ctx.onMobLeave(sl, mob);
            }
        }
    }

    @SubscribeEvent
    public void onLivingDeath(LivingDeathEvent event) {
        if (event.getEntity().level() instanceof ServerLevel sl && event.getEntity() instanceof Mob mob) {
            NpcActivityMarkers.clearAll(mob);
            ServerContext ctx = ServerContext.current();
            if (ctx != null) {
                ctx.leases().forceReleaseActor(mob.getUUID());
            }
            FieldRecords records = FieldRecords.get(sl);
            if (records != null && !records.isReadOnly()) {
                FieldRecords.ActorRecord ar = records.peekActor(mob.getUUID());
                if (ar != null) {
                    ar.clearChangeLock();
                    ar.setConfirmedDeadAt(ManagedCasterState.gameTime(mob));
                    FieldRecords.EconomyRecord econ = records.peekEconomy(mob.getUUID());
                    if (econ != null) {
                        econ.clearLatchedPhases();
                    }
                    records.markModified();
                } else {
                    records.removeEconomy(mob.getUUID());
                }
            }
        }
    }

    @SubscribeEvent
    public void onLevelUnload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel sl) {
            ServerContext ctx = ServerContext.current();
            if (ctx != null) {
                ctx.onLevelUnload(sl);
            }
        }
    }

    @SubscribeEvent
    public void onServerTickLifecycle(TickEvent.ServerTickEvent event) {
        ServerContext ctx = ServerContext.current();
        if (ctx == null) {
            return;
        }
        long now = ctx.overworldGameTime();
        if (event.phase == TickEvent.Phase.START) {
            CastTelemetry.onServerTickStart();
            // §12 Scheduling: expire abandoned reservations at tick start.
            ctx.leases().expireStale(now);
            return;
        }
        // Tick neutral field systems at END: timed instructions, practical care, observations, open Tomes (§12).
        InstructionService.tick(ctx);
        FieldCareService.tick(ctx);
        ObservationService.tick(ctx);
        TomeService.tick(ctx);

        // §13 R08: batched compaction of 64 records every 1,200 ticks.
        if (now > 0L && now % FieldRecords.COMPACT_INTERVAL_TICKS == 0L) {
            FieldRecords records = FieldRecords.get(ctx.server());
            if (records != null) {
                records.compactBatch(now, ctx::isMobLoaded);
            }
        }
        CastTelemetry.onServerTickEnd();
    }

    @SubscribeEvent
    public void onServerAboutToStart(net.minecraftforge.event.server.ServerAboutToStartEvent event) {
        ServerContext.attach(event.getServer());
        ActivitiesBridge.tryRegisterProvider();
        if (EasyNpcCompat.isLoaded()) {
            EasyNpcIntegration.activate();
        }
        CustomNpcsCompat.activate();
    }

    @SubscribeEvent
    public void onServerStopped(ServerStoppedEvent event) {
        if (IronsCompat.isLoaded()) {
            com.otectus.magicnpcs.integration.irons.DetachedCastDriver.clearAll();
            com.otectus.magicnpcs.integration.irons.SpellAuditRun.cancelActive();
        }
        ManagedCasterState.clearAll();
        FieldCareService.clearAll();
        InstructionService.clearAll();
        ObservationService.clearAll();
        TomeService.clearAll();
        RecipientEligibility.clearCaches();
        ServerContext.detach(event.getServer());
        CastTelemetry.reset();
        com.otectus.magicnpcs.core.caster.MagicNpcEvents.clear();
        if (EasyNpcCompat.isLoaded()) {
            EasyNpcIntegration.shutdown();
        }
        CustomNpcsCompat.shutdown();
    }
}
