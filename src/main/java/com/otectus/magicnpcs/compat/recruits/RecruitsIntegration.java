package com.otectus.magicnpcs.compat.recruits;

import com.otectus.magicnpcs.MagicNpcs;
import com.otectus.magicnpcs.compat.BridgeStatus;
import com.otectus.magicnpcs.core.adapter.NpcAdapters;
import net.minecraftforge.fml.ModList;

import java.util.Set;

/**
 * Registers the Villager Recruits adapter and publishes its {@link BridgeStatus}. Referenced ONLY
 * inside the {@code RecruitsCompat.isLoaded()} guard in {@link MagicNpcs}.
 */
public final class RecruitsIntegration {
    private RecruitsIntegration() {}

    public static void init() {
        String ver = ModList.get().getModContainerById("recruits")
                .map(c -> c.getModInfo().getVersion().toString()).orElse("unknown");
        NpcAdapters.register(new RecruitsAdapter());
        BridgeStatus.register(new BridgeStatus("recruits", "Villager Recruits",
                BridgeStatus.State.ACTIVE, ver,
                Set.of("ownership", "rank_scaling", "orders", "passive_rescue", "diplomacy"), ""));
        MagicNpcs.LOGGER.info("Villager Recruits {} adapter registered (rank-scaled mana + live ownership + orders).", ver);
    }
}
