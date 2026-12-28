package com.otectus.magicnpcs.client;

import com.otectus.magicnpcs.MagicNpcs;
import com.otectus.magicnpcs.client.compat.conversations.ConversationsClientBridge;
import com.otectus.magicnpcs.client.tome.TomeClientHandler;
import com.otectus.magicnpcs.config.MagicNpcsConfig;
import com.otectus.magicnpcs.network.TomeClientPayloadRouter;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.event.config.ModConfigEvent;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;

/**
 * Physical-client mod entrypoint for Magic NPCs on NeoForge 1.21.1.
 *
 * <p>Installs the S2C payload router handlers and registers optional client-side companion bridges
 * without ever exposing client classes to the dedicated server classloader.
 */
@Mod(value = MagicNpcs.MODID, dist = Dist.CLIENT)
public final class MagicNpcsClient {

    public MagicNpcsClient(IEventBus modEventBus) {
        TomeClientPayloadRouter.install(
                TomeClientHandler::onOpenTome,
                TomeClientHandler::onTomeResult,
                TomeClientHandler::onFeatures
        );
        modEventBus.addListener(this::clientSetup);
        modEventBus.addListener(this::onConfigLoad);
        modEventBus.addListener(this::onConfigReload);
    }

    private void clientSetup(final FMLClientSetupEvent event) {
        event.enqueueWork(ConversationsClientBridge::registerOnClient);
    }

    private void onConfigLoad(final ModConfigEvent.Loading event) {
        if (event.getConfig().getSpec() == MagicNpcsConfig.COMMON_SPEC) {
            ConversationsClientBridge.refreshStatus();
        }
    }

    private void onConfigReload(final ModConfigEvent.Reloading event) {
        if (event.getConfig().getSpec() == MagicNpcsConfig.COMMON_SPEC) {
            ConversationsClientBridge.refreshStatus();
        }
    }
}
