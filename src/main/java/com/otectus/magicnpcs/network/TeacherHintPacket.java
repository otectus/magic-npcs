package com.otectus.magicnpcs.network;

import com.otectus.magicnpcs.MagicNpcs;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.UUID;

/**
 * C2S payload: Read-only teacher summary request triggered from MCA: Conversations
 * cinematic option {@code magicnpcs:ask_teacher} (§9 R14, §13). Carries villager UUID only.
 */
public record TeacherHintPacket(UUID villagerUuid) implements CustomPacketPayload {

    public static final Type<TeacherHintPacket> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(MagicNpcs.MODID, "teacher_hint"));

    public static final StreamCodec<FriendlyByteBuf, TeacherHintPacket> STREAM_CODEC =
            StreamCodec.ofMember(TeacherHintPacket::encode, TeacherHintPacket::decode);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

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
