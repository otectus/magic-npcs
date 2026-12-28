package com.otectus.magicnpcs.network;

import com.otectus.magicnpcs.MagicNpcs;
import com.otectus.magicnpcs.compat.BridgeStatus;
import com.otectus.magicnpcs.compat.IronsCompat;
import com.otectus.magicnpcs.config.MagicNpcsConfig;
import com.otectus.magicnpcs.core.training.TomeService;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * Forge 1.20.1 {@link SimpleChannel} {@code magicnpcs:tome} (protocol {@code "1"}), requiring exact
 * matching client/server protocol on both sides (§13 R06/R08).
 *
 * <p>Client packet dispatch uses {@link DistExecutor#unsafeRunWhenOn(Dist, Supplier)} so dedicated
 * servers never load any {@code client/} class.
 */
public final class TomeChannel {

    public static final ResourceLocation CHANNEL_ID = new ResourceLocation(MagicNpcs.MODID, "tome");

    private static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            CHANNEL_ID,
            () -> TomeProtocol.PROTOCOL_VERSION,
            TomeProtocol.PROTOCOL_VERSION::equals,
            TomeProtocol.PROTOCOL_VERSION::equals);

    private static final AtomicBoolean REGISTERED = new AtomicBoolean(false);
    private static final AtomicInteger FEATURE_REV = new AtomicInteger(1);

    private TomeChannel() {}

    /** Register all 5 discriminators exactly once during FMLCommonSetupEvent. */
    public static void register() {
        if (!REGISTERED.compareAndSet(false, true)) {
            return;
        }
        CHANNEL.messageBuilder(OpenTomePacket.class, 0, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(OpenTomePacket::encode)
                .decoder(OpenTomePacket::decode)
                .consumerMainThread(TomeChannel::handleOpenTome)
                .add();

        CHANNEL.messageBuilder(TomeActionPacket.class, 1, NetworkDirection.PLAY_TO_SERVER)
                .encoder(TomeActionPacket::encode)
                .decoder(TomeActionPacket::decode)
                .consumerMainThread(TomeChannel::handleTomeAction)
                .add();

        CHANNEL.messageBuilder(TomeResultPacket.class, 2, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(TomeResultPacket::encode)
                .decoder(TomeResultPacket::decode)
                .consumerMainThread(TomeChannel::handleTomeResult)
                .add();

        CHANNEL.messageBuilder(TeacherHintPacket.class, 3, NetworkDirection.PLAY_TO_SERVER)
                .encoder(TeacherHintPacket::encode)
                .decoder(TeacherHintPacket::decode)
                .consumerMainThread(TomeChannel::handleTeacherHint)
                .add();

        CHANNEL.messageBuilder(FeaturesPacket.class, 4, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(FeaturesPacket::encode)
                .decoder(FeaturesPacket::decode)
                .consumerMainThread(TomeChannel::handleFeatures)
                .add();
    }

    // --- Outbound helpers ------------------------------------------------------------------------

    public static void sendToPlayer(ServerPlayer player, Object packet) {
        if (player == null || packet == null || player.connection == null) {
            return;
        }
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), packet);
    }

    public static void sendToServer(Object packet) {
        if (packet == null) {
            return;
        }
        CHANNEL.sendToServer(packet);
    }

    public static FeaturesPacket buildFeaturesPacket() {
        int bits = 0;
        if (MagicNpcsConfig.fieldEnabled()) bits |= TomeProtocol.FEAT_FIELD_ENABLED;
        if (MagicNpcsConfig.fieldPracticalCare()) bits |= TomeProtocol.FEAT_PRACTICAL_CARE;
        if (MagicNpcsConfig.fieldMagicalLessons()) bits |= TomeProtocol.FEAT_MAGICAL_LESSONS;
        if (MagicNpcsConfig.fieldIndependentStudy()) bits |= TomeProtocol.FEAT_INDEPENDENT_STUDY;
        if (IronsCompat.isLoaded() && MagicNpcsConfig.spellcastingEnabled()) bits |= TomeProtocol.FEAT_IRONS_ACTIVE;
        BridgeStatus mca = BridgeStatus.get("mca");
        if (mca != null && mca.isOperational()) bits |= TomeProtocol.FEAT_MCA_ACTIVE;
        BridgeStatus conv = BridgeStatus.get("mcaconversations");
        if (MagicNpcsConfig.integrationConversationsEnabled()
                && MagicNpcsConfig.fieldEnabled()
                && (conv == null || conv.isOperational())) {
            bits |= TomeProtocol.FEAT_CONVERSATIONS_ACTIVE;
        }
        if (MagicNpcsConfig.SCHOOLS_ITEM_ENABLED.get()) bits |= TomeProtocol.FEAT_TOME_ENABLED;
        return new FeaturesPacket(FEATURE_REV.incrementAndGet(), bits, List.of(
                MagicNpcsConfig.fieldSupplyLimit(),
                MagicNpcsConfig.fieldInstructTicks(),
                MagicNpcsConfig.fieldTeachTicks(),
                MagicNpcsConfig.fieldStudyTicks(),
                MagicNpcsConfig.fieldObserveTicks()
        ));
    }

    public static void syncFeaturesTo(ServerPlayer player) {
        sendToPlayer(player, buildFeaturesPacket());
    }

    public static void syncFeaturesToAll(MinecraftServer server) {
        if (server == null) {
            return;
        }
        FeaturesPacket pkt = buildFeaturesPacket();
        for (ServerPlayer sp : server.getPlayerList().getPlayers()) {
            sendToPlayer(sp, pkt);
        }
    }

    // --- Inbound handlers ------------------------------------------------------------------------

    private static void handleOpenTome(OpenTomePacket pkt, Supplier<NetworkEvent.Context> ctxSupplier) {
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () ->
                com.otectus.magicnpcs.client.tome.TomeClientHandler.onOpenTome(pkt));
        ctxSupplier.get().setPacketHandled(true);
    }

    private static void handleTomeResult(TomeResultPacket pkt, Supplier<NetworkEvent.Context> ctxSupplier) {
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () ->
                com.otectus.magicnpcs.client.tome.TomeClientHandler.onTomeResult(pkt));
        ctxSupplier.get().setPacketHandled(true);
    }

    private static void handleFeatures(FeaturesPacket pkt, Supplier<NetworkEvent.Context> ctxSupplier) {
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () ->
                com.otectus.magicnpcs.client.tome.TomeClientHandler.onFeatures(pkt));
        ctxSupplier.get().setPacketHandled(true);
    }

    private static void handleTomeAction(TomeActionPacket pkt, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ServerPlayer sender = ctx.getSender();
        if (sender != null) {
            TomeService.handleActionPacket(sender, pkt);
        }
        ctx.setPacketHandled(true);
    }

    private static void handleTeacherHint(TeacherHintPacket pkt, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ServerPlayer sender = ctx.getSender();
        if (sender != null) {
            TomeService.handleTeacherHint(sender, pkt.villagerUuid());
        }
        ctx.setPacketHandled(true);
    }
}
