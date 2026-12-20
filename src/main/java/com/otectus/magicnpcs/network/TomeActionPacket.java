package com.otectus.magicnpcs.network;

import net.minecraft.network.FriendlyByteBuf;

import java.util.UUID;

/**
 * Discriminator 1 (C2S): Authenticated player action against an open server-issued Tome context.
 * Strictly capped at 512 bytes (§13 R06/R08).
 */
public record TomeActionPacket(
        UUID token,
        int sequence,
        long expectedEpoch,
        long expectedRevision,
        TomeProtocol.Action action,
        String targetId,
        int count,
        int pageIndex
) {
    public TomeActionPacket {
        targetId = targetId == null ? "" : targetId;
        count = Math.max(0, Math.min(TomeProtocol.MAX_SUPPLY_COUNT, count));
        pageIndex = Math.max(0, Math.min(TomeProtocol.MAX_PAGE_INDEX, pageIndex));
    }

    public void encode(FriendlyByteBuf buf) {
        buf.writeUUID(token);
        buf.writeVarInt(sequence);
        buf.writeVarLong(expectedEpoch);
        buf.writeVarLong(expectedRevision);
        buf.writeEnum(action);
        TomeProtocol.writeBoundedUtf8Bytes(buf, targetId, TomeProtocol.MAX_ACTION_ID_BYTES);
        buf.writeByte(count);
        buf.writeByte(pageIndex);
    }

    public static TomeActionPacket decode(FriendlyByteBuf buf) {
        if (buf.readableBytes() > TomeProtocol.MAX_C2S_BYTES) {
            throw new IllegalArgumentException("TomeActionPacket exceeds 512 byte limit");
        }
        UUID token = buf.readUUID();
        int seq = buf.readVarInt();
        long epoch = buf.readVarLong();
        long rev = buf.readVarLong();
        TomeProtocol.Action action = buf.readEnum(TomeProtocol.Action.class);
        String tid = buf.readUtf(TomeProtocol.MAX_ACTION_ID_BYTES);
        int cnt = Math.max(0, Math.min(TomeProtocol.MAX_SUPPLY_COUNT, buf.readUnsignedByte()));
        int page = Math.max(0, Math.min(TomeProtocol.MAX_PAGE_INDEX, buf.readUnsignedByte()));
        return new TomeActionPacket(token, seq, epoch, rev, action, tid, cnt, page);
    }
}
