package com.otectus.magicnpcs;

import com.otectus.magicnpcs.command.MagicNpcsCommands;
import com.otectus.magicnpcs.compat.BridgeStatus;
import com.otectus.magicnpcs.compat.CustomNpcsCompat;
import com.otectus.magicnpcs.compat.EasyNpcCompat;
import com.otectus.magicnpcs.compat.IronsCompat;
import com.otectus.magicnpcs.compat.RecruitsCompat;
import com.otectus.magicnpcs.compat.activities.ActivitiesBridge;
import com.otectus.magicnpcs.compat.crime.CrimeBridge;
import com.otectus.magicnpcs.compat.easynpc.EasyNpcIntegration;
import com.otectus.magicnpcs.compat.generic.OwnableTeamAdapter;
import com.otectus.magicnpcs.compat.generic.RaidAllyAdapter;
import com.otectus.magicnpcs.compat.generic.SittingPetAdapter;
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
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.event.config.ModConfigEvent;
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
import net.neoforged.fml.event.lifecycle.FMLLoadCompleteEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.AddReloadListenerEvent;
import net.neoforged.neoforge.event.OnDatapackSyncEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.server.ServerLifecycleHooks;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Magic NPCs — lets NPC mobs cast Iron's Spells 'n Spellbooks spells on NeoForge 1.21.1.
 */
@Mod(MagicNpcs.MODID)
public class MagicNpcs {
    public static final String MODID = "magicnpcs";
    public static final Logger LOGGER = LoggerFactory.getLogger(MagicNpcs.class);

    public static final String IRONS_VERIFIED_RANGE = "1.21.1-3.15.x … 1.21.1-3.16.x";

    public MagicNpcs(IEventBus modEventBus, ModContainer modContainer) {
        modEventBus.addListener(this::commonSetup);
        modEventBus.addListener(this::loadComplete);
        modEventBus.addListener(TomeChannel::register);

        modContainer.registerConfig(ModConfig.Type.SERVER, MagicNpcsConfig.SPEC, "magicnpcs-server.toml");
        modContainer.registerConfig(ModConfig.Type.COMMON, MagicNpcsConfig.COMMON_SPEC, "magicnpcs-common.toml");
        modContainer.registerConfig(ModConfig.Type.CLIENT, MagicNpcsConfig.CLIENT_SPEC, "magicnpcs-client.toml");
        modEventBus.addListener(this::onConfigLoad);
        modEventBus.addListener(this::onConfigReload);

        MagicNpcsItems.init(modEventBus);

        NeoForge.EVENT_BUS.register(this);
        NeoForge.EVENT_BUS.register(TomeService.class);

        NpcAdapters.register(new OwnableTeamAdapter());
        NpcAdapters.register(new RaidAllyAdapter());
        NpcAdapters.register(new SittingPetAdapter());

        if (IronsCompat.isLoaded()) {
            IronsIntegration.init(modEventBus);
        }

        McaIntegration.init();

        MobCompatBridge.init();
        CrimeBridge.init();
        KingdomsBridge.init();
        ActivitiesBridge.init();

        if (RecruitsCompat.isLoaded()) {
            RecruitsIntegration.init();
        }

        if (EasyNpcCompat.isLoaded()) {
            EasyNpcIntegration.init();
        }

        CustomNpcsCompat.init(modEventBus);
    }

    private void onConfigLoad(final ModConfigEvent.Loading event) {
        if (event.getConfig().getSpec() == MagicNpcsConfig.SPEC) {
            MagicNpcsConfig.invalidateCaches();
            MagicNpcsConfig.warnOnLegacyKeys();
            refreshAllBridgeStatuses();
        } else if (event.getConfig().getSpec() == MagicNpcsConfig.COMMON_SPEC) {
            MagicNpcsConfig.invalidateCaches();
            refreshAllBridgeStatuses();
        }
    }

    private void onConfigReload(final ModConfigEvent.Reloading event) {
        if (event.getConfig().getSpec() == MagicNpcsConfig.COMMON_SPEC) {
            MagicNpcsConfig.invalidateCaches();
            refreshAllBridgeStatuses();
            MinecraftServer srv = ServerLifecycleHooks.getCurrentServer();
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
        MagicNpcsConfig.invalidateCaches();
        refreshAllBridgeStatuses();
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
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

    private void commonSetup(final FMLCommonSetupEvent event) {
        logProvenance();
        if (!IronsCompat.isLoaded()) {
            LOGGER.info("Iron's Spellbooks not detected — Magic NPCs spellcasting is disabled; field care and Tome remain active.");
            return;
        }
        LOGGER.info("Magic NPCs common setup complete; Iron's Spellbooks integration active.");
    }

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

    @SubscribeEvent
    public void onServerStarted(ServerStartedEvent event) {
        if (IronsCompat.isLoaded()) {
            com.otectus.magicnpcs.integration.irons.DetachedCastDriver.armForNewServer();
        }
    }

    @SubscribeEvent
    public void onAddReloadListener(AddReloadListenerEvent event) {
        event.addListener(new SpellManifestLoader());
        event.addListener(new LoadoutManager());
        event.addListener(new TrainingReloadListener());
    }

    @SubscribeEvent
    public void onDatapackReloadNeutral(OnDatapackSyncEvent event) {
        if (event.getPlayer() == null) {
            TomeService.invalidateAllContextsOnReload();
        }
    }

    @SubscribeEvent
    public void onLivingDamageNeutral(LivingDamageEvent.Pre event) {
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
    public void onServerTickPre(ServerTickEvent.Pre event) {
        ServerContext ctx = ServerContext.current();
        if (ctx == null) {
            return;
        }
        CastTelemetry.onServerTickStart();
        ctx.leases().expireStale(ctx.overworldGameTime());
    }

    @SubscribeEvent
    public void onServerTickPost(ServerTickEvent.Post event) {
        ServerContext ctx = ServerContext.current();
        if (ctx == null) {
            return;
        }
        long now = ctx.overworldGameTime();
        InstructionService.tick(ctx);
        FieldCareService.tick(ctx);
        ObservationService.tick(ctx);
        TomeService.tick(ctx);

        if (now > 0L && now % FieldRecords.COMPACT_INTERVAL_TICKS == 0L) {
            FieldRecords records = FieldRecords.get(ctx.server());
            if (records != null) {
                records.compactBatch(now, ctx::isMobLoaded);
            }
        }
        CastTelemetry.onServerTickEnd();
    }

    @SubscribeEvent
    public void onServerAboutToStart(ServerAboutToStartEvent event) {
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
