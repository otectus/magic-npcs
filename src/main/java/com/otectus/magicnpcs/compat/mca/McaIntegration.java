package com.otectus.magicnpcs.compat.mca;

import com.otectus.magicnpcs.MagicNpcs;
import com.otectus.magicnpcs.compat.BridgeStatus;
import com.otectus.magicnpcs.config.MagicNpcsConfig;
import com.otectus.magicnpcs.core.SchoolData;
import com.otectus.magicnpcs.core.adapter.NpcAdapters;
import com.otectus.magicnpcs.core.assignment.HostPolicyHooks;
import com.otectus.magicnpcs.core.caster.ManagedCasterState;
import com.otectus.magicnpcs.core.caster.NpcActivityMarkers;
import com.otectus.magicnpcs.core.persistence.FieldRecords;
import com.otectus.magicnpcs.core.runtime.ServerContext;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Mob;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModList;

import java.util.Set;

/**
 * Isolated MCA Reborn 7.7.6+1.20.1 integration lifecycle, status reporting, and conversion/revival
 * guard (§8 R10–R12).
 */
public final class McaIntegration {

    public static final String MOD_ID = "mca";

    private static McaResidentView residentView;

    private McaIntegration() {}

    public static void init() {
        if (!ModList.get().isLoaded(MOD_ID)) {
            BridgeStatus.register(new BridgeStatus(
                    MOD_ID, "MCA Reborn", BridgeStatus.State.ABSENT, "", Set.of(), ""));
            return;
        }
        String version = ModList.get().getModContainerById(MOD_ID)
                .map(c -> c.getModInfo().getVersion().toString()).orElse("unknown");

        McaBinding binding = McaBinding.probe(MagicNpcs.class.getClassLoader(), true);
        residentView = new McaResidentView(binding);
        HostPolicyHooks.setMcaHook(residentView);
        NpcAdapters.register(new McaAdapter(residentView));
        MinecraftForge.EVENT_BUS.register(McaIntegration.class);

        if (!binding.operational()) {
            BridgeStatus.register(new BridgeStatus(
                    MOD_ID, "MCA Reborn", BridgeStatus.State.UNSUPPORTED, version, Set.of("bystander_safety"),
                    binding.failureReason()));
            MagicNpcs.LOGGER.warn("[magicnpcs] MCA Reborn {} detected, but critical bindings failed ({}); "
                    + "MCA casting & training quarantined while bystander safety stays active.",
                    version, binding.failureReason());
            return;
        }

        refreshConfigStatus(version);
        MagicNpcs.LOGGER.info("[magicnpcs] MCA Reborn {} integration bound cleanly via root '{}'.",
                version, binding.resolvedRoot());
    }

    /** Recompute DISABLED vs ACTIVE status once common config is loaded/reloaded. */
    public static void refreshConfigStatus() {
        if (residentView == null || !residentView.isOperational()) {
            return;
        }
        String version = ModList.get().getModContainerById(MOD_ID)
                .map(c -> c.getModInfo().getVersion().toString()).orElse("unknown");
        refreshConfigStatus(version);
    }

    private static void refreshConfigStatus(String version) {
        if (!MagicNpcsConfig.isMcaCompatEnabled()) {
            BridgeStatus.register(new BridgeStatus(
                    MOD_ID, "MCA Reborn", BridgeStatus.State.DISABLED, version, Set.of("bystander_safety"),
                    "compat.mca is false in config/magicnpcs-common.toml"));
        } else {
            BridgeStatus.register(new BridgeStatus(
                    MOD_ID, "MCA Reborn", BridgeStatus.State.ACTIVE, version,
                    Set.of("residents", "roles", "mentors", "family", "villages", "social_feedback"), ""));
        }
    }

    /**
     * Handle MCA zombie conversion and verified same-UUID revival (§8 R10 & R12):
     * - ZombieVillagerEntityMCA disarms any lingering lease/state immediately while leaving dormant history intact;
     * - A returning adult VillagerEntityMCA with matching UUID restores its compact MCA intent backup
     *   ONLY after verifying non-deceased FamilyTreeNode, adult identity, and empty local school marker.
     */
    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void onEntityJoin(EntityJoinLevelEvent event) {
        if (residentView == null
                || !(event.getLevel() instanceof ServerLevel sl)
                || !(event.getEntity() instanceof Mob mob)) {
            return;
        }
        McaBinding binding = residentView.binding();

        // 1. Infection / conversion to ZombieVillagerEntityMCA: block & disarm immediately (§8 R12).
        if (binding.isZombieVillagerEntity(mob)) {
            NpcActivityMarkers.clearAll(mob);
            ServerContext ctx = ServerContext.current();
            if (ctx != null) {
                ctx.leases().forceReleaseActor(mob.getUUID());
            }
            ManagedCasterState.forget(mob);
            return;
        }
        if (!residentView.isOperational()) {
            return;
        }

        // 2. Verified same-UUID revival of an adult VillagerEntityMCA (§8 R12 & §13 R08).
        if (residentView.isVerifiedAdultResident(mob) && MagicNpcsConfig.isMcaCompatEnabled()) {
            if (residentView.isDeceasedInFamilyTree(sl, mob.getUUID())) {
                return; // Missing non-deceased proof leaves dormant history un-replayed!
            }
            FieldRecords records = FieldRecords.get(sl);
            if (records == null || records.isReadOnly()) {
                return;
            }
            FieldRecords.ActorRecord ar = records.peekActor(mob.getUUID());
            if (ar != null && ar.confirmedDeadAt() > 0L) {
                // Existing entity NBT always wins on a conflicting return (§13 R08).
                if (SchoolData.getRaw(mob) == null && ar.mcaBackupMode() != null) {
                    if ("MANUAL_SCHOOL".equals(ar.mcaBackupMode()) && ar.mcaBackupSchool() != null) {
                        SchoolData.set(mob, ar.mcaBackupSchool(), true,
                                com.otectus.magicnpcs.api.event.MagicNpcSchoolChangedEvent.ChangeSource.COMMAND);
                        mob.addTag("magicnpcs.school");
                    } else if ("MANUAL_DISABLED".equals(ar.mcaBackupMode())) {
                        SchoolData.markNonCaster(mob, true,
                                com.otectus.magicnpcs.api.event.MagicNpcSchoolChangedEvent.ChangeSource.COMMAND);
                        mob.addTag("magicnpcs.school");
                    }
                }
                ar.setConfirmedDeadAt(0L);
                records.markModified();
            }
        }
    }
}
