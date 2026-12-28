package com.otectus.magicnpcs.network;

import net.neoforged.neoforge.network.handling.IPayloadContext;

import java.util.function.Consumer;

/**
 * Neutral S2C payload router so {@link TomeChannel} never names any {@code client/} class on a
 * dedicated server. The physical client entrypoint installs the three client handlers during client
 * initialization.
 */
public final class TomeClientPayloadRouter {

    private static volatile Consumer<OpenTomePacket> openTomeHandler = pkt -> {};
    private static volatile Consumer<TomeResultPacket> tomeResultHandler = pkt -> {};
    private static volatile Consumer<FeaturesPacket> featuresHandler = pkt -> {};

    private TomeClientPayloadRouter() {}

    public static void install(Consumer<OpenTomePacket> onOpenTome,
                               Consumer<TomeResultPacket> onTomeResult,
                               Consumer<FeaturesPacket> onFeatures) {
        openTomeHandler = onOpenTome != null ? onOpenTome : pkt -> {};
        tomeResultHandler = onTomeResult != null ? onTomeResult : pkt -> {};
        featuresHandler = onFeatures != null ? onFeatures : pkt -> {};
    }

    public static void handleOpenTome(OpenTomePacket pkt, IPayloadContext ctx) {
        ctx.enqueueWork(() -> openTomeHandler.accept(pkt));
    }

    public static void handleTomeResult(TomeResultPacket pkt, IPayloadContext ctx) {
        ctx.enqueueWork(() -> tomeResultHandler.accept(pkt));
    }

    public static void handleFeatures(FeaturesPacket pkt, IPayloadContext ctx) {
        ctx.enqueueWork(() -> featuresHandler.accept(pkt));
    }
}
