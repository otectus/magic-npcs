package com.otectus.magicnpcs.network;

import net.minecraft.network.FriendlyByteBuf;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Discriminator 2 (S2C): Authoritative response to a {@link TomeActionPacket}, carrying updated
 * revision/DTO, close flag, feedback message key + args, or local progress countdown end tick.
 */
public record TomeResultPacket(
        UUID token,
        int sequence,
        long catalogEpoch,
        long actorRevision,
        long serverGameTime,
        TomeProtocol.ResultCode code,
        String messageKey,
        List<String> messageArgs,
        boolean closeScreen,
        TomeProtocol.TomeDto updatedDto,
        long progressEndTick
) {
    public TomeResultPacket {
        messageKey = TomeProtocol.clampChars(messageKey == null ? "" : messageKey, TomeProtocol.MAX_KEY_CHARS);
        messageArgs = messageArgs == null ? List.of()
                : List.copyOf(messageArgs.subList(0, Math.min(messageArgs.size(), TomeProtocol.MAX_REASON_ARGS)));
    }

    public void encode(FriendlyByteBuf buf) {
        buf.writeUUID(token);
        buf.writeVarInt(sequence);
        buf.writeVarLong(catalogEpoch);
        buf.writeVarLong(actorRevision);
        buf.writeVarLong(serverGameTime);
        buf.writeEnum(code);
        TomeProtocol.writeBoundedString(buf, messageKey, TomeProtocol.MAX_KEY_CHARS);
        buf.writeVarInt(messageArgs.size());
        for (String arg : messageArgs) {
            TomeProtocol.writeBoundedString(buf, arg, TomeProtocol.MAX_NAME_CHARS);
        }
        buf.writeBoolean(closeScreen);
        buf.writeBoolean(updatedDto != null);
        if (updatedDto != null) {
            updatedDto.write(buf);
        }
        buf.writeVarLong(progressEndTick);
    }

    public static TomeResultPacket decode(FriendlyByteBuf buf) {
        if (buf.readableBytes() > TomeProtocol.MAX_S2C_BYTES) {
            throw new IllegalArgumentException("TomeResultPacket exceeds 16 KiB limit");
        }
        UUID token = buf.readUUID();
        int seq = buf.readVarInt();
        long epoch = buf.readVarLong();
        long rev = buf.readVarLong();
        long now = buf.readVarLong();
        TomeProtocol.ResultCode code = buf.readEnum(TomeProtocol.ResultCode.class);
        String msgKey = TomeProtocol.readBoundedString(buf, TomeProtocol.MAX_KEY_CHARS);
        int argCount = Math.min(TomeProtocol.MAX_REASON_ARGS, Math.max(0, buf.readVarInt()));
        List<String> args = new ArrayList<>(argCount);
        for (int i = 0; i < argCount; i++) {
            args.add(TomeProtocol.readBoundedString(buf, TomeProtocol.MAX_NAME_CHARS));
        }
        boolean close = buf.readBoolean();
        TomeProtocol.TomeDto dto = buf.readBoolean() ? TomeProtocol.TomeDto.read(buf) : null;
        long progressEnd = buf.readVarLong();
        return new TomeResultPacket(token, seq, epoch, rev, now, code, msgKey, args, close, dto, progressEnd);
    }
}
