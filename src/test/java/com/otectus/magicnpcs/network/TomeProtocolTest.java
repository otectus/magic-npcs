package com.otectus.magicnpcs.network;

import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies wire round-trips and strict §13 byte/size bounds for all 5 {@code magicnpcs:tome}
 * packets (OpenTome, TomeAction, TomeResult, TeacherHint, Features).
 */
class TomeProtocolTest {

    @Test
    void allFivePacketsRoundTripAndClampBounds() {
        UUID token = UUID.randomUUID();
        UUID actor = UUID.randomUUID();

        // Build > 12 rows and > 8 spell summaries to verify DTO clamps before encode.
        List<TomeProtocol.RowDto> tooManyRows = new ArrayList<>();
        List<String> tooManySpells = List.of("a", "b", "c", "d", "e", "f", "g", "h", "i", "j");
        for (int i = 0; i < 20; i++) {
            tooManyRows.add(new TomeProtocol.RowDto("row:" + i, "title." + i, "sub." + i,
                    "magicnpcs:textures/gui/tome/teach.png", TomeProtocol.Action.PREVIEW,
                    true, i == 0, false, false, "", tooManySpells));
        }

        TomeProtocol.TomeDto dto = new TomeProtocol.TomeDto(
                TomeProtocol.Page.SCHOOLS, 0, 2, "X".repeat(150), "role.magicnpcs.healer",
                "gui.magicnpcs.source.village", "school.irons_spellbooks.holy", "desc",
                "lesson.magicnpcs.dress_wounds.title", true, 4, 6, 80, 90, 12,
                "message.magicnpcs.care.ready", List.of("1", "2", "3", "4", "5", "6", "7", "8", "9"),
                "message.magicnpcs.teacher.ready", TomeProtocol.CAP_CAN_SCHOOLS,
                tooManyRows, new TomeProtocol.PreviewDto(TomeProtocol.Action.SET, "irons_spellbooks:holy",
                        0, "head", "before", "after", "cost", "", 40),
                1234L, "gui.magicnpcs.progress.active");

        assertEquals(TomeProtocol.MAX_ROWS_PER_PAGE, dto.rows().size());
        assertEquals(TomeProtocol.MAX_SPELL_SUMMARIES, dto.rows().get(0).spellSummaries().size());
        assertEquals(TomeProtocol.MAX_NAME_CHARS, dto.subjectName().length());
        assertEquals(TomeProtocol.MAX_REASON_ARGS, dto.statusReasonArgs().size());

        // 0: OpenTomePacket
        FriendlyByteBuf b0 = new FriendlyByteBuf(Unpooled.buffer());
        OpenTomePacket p0 = new OpenTomePacket(token, actor, 3L, 7L, 900L, 300L, dto);
        p0.encode(b0);
        OpenTomePacket d0 = OpenTomePacket.decode(b0);
        assertEquals(token, d0.token());
        assertEquals(actor, d0.actorUuid());
        assertEquals(dto, d0.dto());

        // 1: TomeActionPacket
        FriendlyByteBuf b1 = new FriendlyByteBuf(Unpooled.buffer());
        TomeActionPacket p1 = new TomeActionPacket(token, 5, 3L, 7L, TomeProtocol.Action.SUPPLY, "wrap", 4, 1);
        p1.encode(b1);
        assertTrue(b1.readableBytes() <= TomeProtocol.MAX_C2S_BYTES);
        assertEquals(p1, TomeActionPacket.decode(b1));

        // 2: TomeResultPacket
        FriendlyByteBuf b2 = new FriendlyByteBuf(Unpooled.buffer());
        TomeResultPacket p2 = new TomeResultPacket(token, 5, 3L, 8L, 305L, TomeProtocol.ResultCode.COMPLETED,
                "message.magicnpcs.supply.accepted", List.of("4"), false, dto, 0L);
        p2.encode(b2);
        assertEquals(p2, TomeResultPacket.decode(b2));

        // 3: TeacherHintPacket
        FriendlyByteBuf b3 = new FriendlyByteBuf(Unpooled.buffer());
        TeacherHintPacket p3 = new TeacherHintPacket(actor);
        p3.encode(b3);
        assertEquals(p3, TeacherHintPacket.decode(b3));

        // 4: FeaturesPacket
        FriendlyByteBuf b4 = new FriendlyByteBuf(Unpooled.buffer());
        FeaturesPacket p4 = new FeaturesPacket(2, TomeProtocol.FEAT_FIELD_ENABLED | TomeProtocol.FEAT_PRACTICAL_CARE,
                List.of(6, 60, 40, 100, 1200));
        p4.encode(b4);
        assertEquals(p4, FeaturesPacket.decode(b4));
    }

    @Test
    void oversizedC2SAndS2CPayloadsAreRejectedBeforeAllocation() {
        FriendlyByteBuf hugeC2S = new FriendlyByteBuf(Unpooled.wrappedBuffer(new byte[TomeProtocol.MAX_C2S_BYTES + 1]));
        assertThrows(IllegalArgumentException.class, () -> TomeActionPacket.decode(hugeC2S));

        FriendlyByteBuf hugeS2C = new FriendlyByteBuf(Unpooled.wrappedBuffer(new byte[TomeProtocol.MAX_S2C_BYTES + 1]));
        assertThrows(IllegalArgumentException.class, () -> OpenTomePacket.decode(hugeS2C));
    }

    /** MN-AUD-020: multi-byte UTF-8 truncation backs up to codepoint boundaries with zero U+FFFD corruption. */
    @Test
    void multiByteUtf8TruncationNeverSlicesMidCodepoint() {
        String[] samples = {
                "é".repeat(60),       // 2-byte codepoints
                "魔法師".repeat(30),   // 3-byte codepoints
                "🧙".repeat(25)       // 4-byte surrogate-pair codepoints
        };
        for (String sample : samples) {
            for (int limit : new int[]{61, 62, 63, 64, 65}) {
                FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
                TomeProtocol.writeBoundedUtf8Bytes(buf, sample, limit);
                String decoded = TomeProtocol.readBoundedString(buf, limit);
                assertTrue(decoded.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= limit,
                        "decoded UTF-8 byte length must stay <= " + limit);
                assertFalse(decoded.contains("\uFFFD"),
                        "truncating at limit=" + limit + " sliced mid-codepoint and produced U+FFFD: " + decoded);
                assertTrue(sample.startsWith(decoded),
                        "truncated string must remain an exact valid prefix of the input");
            }
        }
    }
}
