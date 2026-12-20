package com.otectus.magicnpcs.network;

import net.minecraft.network.FriendlyByteBuf;

import java.util.UUID;

/**
 * Discriminator 0 (S2C): Opens or refreshes the School Tome screen with a server-issued context token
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
) {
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
