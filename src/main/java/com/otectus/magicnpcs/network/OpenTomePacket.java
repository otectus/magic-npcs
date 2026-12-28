package com.otectus.magicnpcs.network;

import com.otectus.magicnpcs.MagicNpcs;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.UUID;

/**
 * S2C payload: Opens or refreshes the School Tome screen with a server-issued context token
 * and strictly bounded display DTO (§13 R06/R08).
 */
public record OpenTomePacket(
        UUID token,
        UUID actorUuid,
        long catalogEpoch,
        long actorRevision,
        long expiresAtTick,
        long serverGameTime,
        TomeProtocol.TomeDto dto
) implements CustomPacketPayload {

    public static final Type<OpenTomePacket> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(MagicNpcs.MODID, "open_tome"));

    public static final StreamCodec<FriendlyByteBuf, OpenTomePacket> STREAM_CODEC =
            StreamCodec.ofMember(OpenTomePacket::encode, OpenTomePacket::decode);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public void encode(FriendlyByteBuf buf) {
        buf.writeUUID(token);
        buf.writeBoolean(actorUuid != null);
        if (actorUuid != null) {
            buf.writeUUID(actorUuid);
        }
        buf.writeVarLong(catalogEpoch);
        buf.writeVarLong(actorRevision);
        buf.writeVarLong(expiresAtTick);
        buf.writeVarLong(serverGameTime);
        dto.write(buf);
    }

    public static OpenTomePacket decode(FriendlyByteBuf buf) {
        if (buf.readableBytes() > TomeProtocol.MAX_S2C_BYTES) {
            throw new IllegalArgumentException("OpenTomePacket exceeds 16 KiB limit");
        }
        UUID token = buf.readUUID();
        UUID actor = buf.readBoolean() ? buf.readUUID() : null;
        long epoch = buf.readVarLong();
        long rev = buf.readVarLong();
        long exp = buf.readVarLong();
        long now = buf.readVarLong();
        TomeProtocol.TomeDto dto = TomeProtocol.TomeDto.read(buf);
        return new OpenTomePacket(token, actor, epoch, rev, exp, now, dto);
    }
}
