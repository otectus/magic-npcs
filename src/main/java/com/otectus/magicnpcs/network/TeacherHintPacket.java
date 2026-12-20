package com.otectus.magicnpcs.network;

import net.minecraft.network.FriendlyByteBuf;

import java.util.UUID;

/**
 * Discriminator 3 (C2S): Read-only teacher summary request triggered from MCA: Conversations
 * cinematic option {@code magicnpcs:ask_teacher} (§9 R14, §13). Carries villager UUID only.
 */
public record TeacherHintPacket(UUID villagerUuid) {

    public void encode(FriendlyByteBuf buf) {
        buf.writeUUID(villagerUuid);
    }

    public static TeacherHintPacket decode(FriendlyByteBuf buf) {
        if (buf.readableBytes() > 64) {
            throw new IllegalArgumentException("TeacherHintPacket exceeds size bound");
        }
        return new TeacherHintPacket(buf.readUUID());
    }
}
