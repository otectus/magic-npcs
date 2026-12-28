package com.otectus.magicnpcs.network;

import com.otectus.magicnpcs.MagicNpcs;
import com.otectus.magicnpcs.compat.BridgeStatus;
import com.otectus.magicnpcs.compat.IronsCompat;
import com.otectus.magicnpcs.config.MagicNpcsConfig;
import com.otectus.magicnpcs.core.training.TomeService;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * NeoForge 1.21.1 custom payload registration for {@code magicnpcs} (protocol {@code "1"}),
 * requiring exact matching client/server protocol on both sides (§13 R06/R08).
 *
 * <p>Client packet dispatch goes through {@link TomeClientPayloadRouter}, whose handlers are
 * installed exclusively by the {@code Dist.CLIENT} entrypoint so dedicated servers never load any
 * {@code client/} class.
 */
public final class TomeChannel {

    public static final ResourceLocation CHANNEL_ID =
            ResourceLocation.fromNamespaceAndPath(MagicNpcs.MODID, "tome");

    private static final AtomicInteger FEATURE_REV = new AtomicInteger(1);

    private TomeChannel() {}

    /** Register all 5 payloads on the mod bus during RegisterPayloadHandlersEvent. */
    public static void register(RegisterPayloadHandlersEvent event) {
        PayloadRegistrar registrar = event.registrar(TomeProtocol.PROTOCOL_VERSION);

        registrar.playToClient(OpenTomePacket.TYPE, OpenTomePacket.STREAM_CODEC,
                TomeClientPayloadRouter::handleOpenTome);

        registrar.playToServer(TomeActionPacket.TYPE, TomeActionPacket.STREAM_CODEC,
                TomeChannel::handleTomeAction);

        registrar.playToClient(TomeResultPacket.TYPE, TomeResultPacket.STREAM_CODEC,
                TomeClientPayloadRouter::handleTomeResult);

        registrar.playToServer(TeacherHintPacket.TYPE, TeacherHintPacket.STREAM_CODEC,
                TomeChannel::handleTeacherHint);

        registrar.playToClient(FeaturesPacket.TYPE, FeaturesPacket.STREAM_CODEC,
                TomeClientPayloadRouter::handleFeatures);
    }

    // --- Outbound helpers ------------------------------------------------------------------------

    public static void sendToPlayer(ServerPlayer player, CustomPacketPayload packet) {
        if (player == null || packet == null || player.connection == null) {
            return;
        }
        PacketDistributor.sendToPlayer(player, packet);
    }

    public static void sendToServer(CustomPacketPayload packet) {
        if (packet == null) {
            return;
        }
        PacketDistributor.sendToServer(packet);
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

    // --- Server-side inbound handlers ------------------------------------------------------------

    private static void handleTomeAction(TomeActionPacket pkt, IPayloadContext ctx) {
        ctx.enqueueWork(() -> {
            if (ctx.player() instanceof ServerPlayer sender) {
                TomeService.handleActionPacket(sender, pkt);
            }
        });
    }

    private static void handleTeacherHint(TeacherHintPacket pkt, IPayloadContext ctx) {
        ctx.enqueueWork(() -> {
            if (ctx.player() instanceof ServerPlayer sender) {
                TomeService.handleTeacherHint(sender, pkt.villagerUuid());
            }
        });
    }
}
