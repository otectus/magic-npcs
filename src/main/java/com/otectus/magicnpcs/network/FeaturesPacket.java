package com.otectus.magicnpcs.network;

import net.minecraft.network.FriendlyByteBuf;

import java.util.ArrayList;
import java.util.List;

/**
 * Discriminator 4 (S2C): Syncs high-level feature availability bits and bounded display defaults
 * on player login and server config reload (§13 R08). Exposes no private/internal server config.
 */
public record FeaturesPacket(int revision, int featureBits, List<Integer> values) {

    public static final int MAX_VALUES = 16;

    public FeaturesPacket {
        values = values == null ? List.of()
                : List.copyOf(values.subList(0, Math.min(values.size(), MAX_VALUES)));
    }

    public void encode(FriendlyByteBuf buf) {
        buf.writeVarInt(revision);
        buf.writeInt(featureBits);
        buf.writeVarInt(values.size());
        for (int v : values) {
            buf.writeVarInt(v);
        }
    }

    public static FeaturesPacket decode(FriendlyByteBuf buf) {
        if (buf.readableBytes() > TomeProtocol.MAX_S2C_BYTES) {
            throw new IllegalArgumentException("FeaturesPacket exceeds size bound");
        }
        int rev = buf.readVarInt();
        int bits = buf.readInt();
        int count = Math.min(MAX_VALUES, Math.max(0, buf.readVarInt()));
        List<Integer> vals = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            vals.add(buf.readVarInt());
        }
        return new FeaturesPacket(rev, bits, vals);
    }
}
