package com.otectus.magicnpcs.network;

import net.minecraft.network.FriendlyByteBuf;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Neutral bounded DTOs and codec helpers for the {@code magicnpcs:tome} protocol v1 (§13 R06/R08).
 *
 * <p>Strictly enforces every wire bound before allocating arrays or strings:
 * max 12 rows/page, 8 spell summaries, 96 display characters per name, 8 substitution args,
 * 128 UTF-8 bytes per optional action ID, 16 KiB total S2C payload, 512 bytes total C2S payload.
 */
public final class TomeProtocol {

    public static final String PROTOCOL_VERSION = "1";
    public static final int MAX_S2C_BYTES = 16 * 1024;
    public static final int MAX_C2S_BYTES = 512;
    public static final int MAX_ROWS_PER_PAGE = 12;
    public static final int MAX_SPELL_SUMMARIES = 8;
    public static final int MAX_NAME_CHARS = 96;
    public static final int MAX_KEY_CHARS = 128;
    public static final int MAX_REASON_ARGS = 8;
    public static final int MAX_ACTION_ID_BYTES = 128;
    public static final int MAX_SUPPLY_COUNT = 16;
    public static final int MAX_PAGE_INDEX = 63;

    // Capability bits sent in OpenTomePacket
    public static final int CAP_CAN_SCHOOLS = 1 << 0;
    public static final int CAP_CAN_LESSONS = 1 << 1;
    public static final int CAP_CAN_STOP = 1 << 2;
    public static final int CAP_CAN_AUTO = 1 << 3;
    public static final int CAP_CAN_WATCH = 1 << 4;
    public static final int CAP_CAN_SUPPLY = 1 << 5;
    public static final int CAP_CAN_REMOVE_LESSON = 1 << 6;
    public static final int CAP_IRONS_ACTIVE = 1 << 7;
    public static final int CAP_ACCEPT_HELP = 1 << 8;
    public static final int CAP_IS_OPERATOR = 1 << 9;
    public static final int CAP_FIELD_ENABLED = 1 << 10;

    // Feature bits sent in FeaturesPacket
    public static final int FEAT_FIELD_ENABLED = 1 << 0;
    public static final int FEAT_PRACTICAL_CARE = 1 << 1;
    public static final int FEAT_MAGICAL_LESSONS = 1 << 2;
    public static final int FEAT_INDEPENDENT_STUDY = 1 << 3;
    public static final int FEAT_IRONS_ACTIVE = 1 << 4;
    public static final int FEAT_MCA_ACTIVE = 1 << 5;
    public static final int FEAT_CONVERSATIONS_ACTIVE = 1 << 6;
    public static final int FEAT_TOME_ENABLED = 1 << 7;

    private TomeProtocol() {}

    public enum Page {
        FIELD_NOTES,
        INSPECT,
        SCHOOLS,
        LESSONS,
        CONFIRM
    }

    public enum Action {
        INSPECT,
        PAGE,
        PREVIEW,
        WATCH,
        LEARN,
        STUDY,
        TEACH,
        SUPPLY,
        REMOVE,
        SET,
        STOP,
        AUTO,
        OPT_IN,
        CLOSE
    }

    public enum ResultCode {
        OK,
        PREVIEW_READY,
        STARTED_PROGRESS,
        COMPLETED,
        CANCELLED,
        STALE,
        THROTTLED,
        DENIED,
        UNAVAILABLE,
        CLOSE_NOW
    }

    /** One clickable or informational row inside Field notes, Schools, or Lessons (max 12 per page). */
    public record RowDto(
            String id,
            String titleKey,
            String subtitleKey,
            String iconPath,
            Action primaryAction,
            boolean enabled,
            boolean highlighted,
            boolean learnedOrActive,
            boolean demonstrated,
            String disabledReasonKey,
            List<String> spellSummaries
    ) {
        public RowDto {
            id = clampChars(id == null ? "" : id, MAX_KEY_CHARS);
            titleKey = clampChars(titleKey == null ? "" : titleKey, MAX_KEY_CHARS);
            subtitleKey = clampChars(subtitleKey == null ? "" : subtitleKey, MAX_KEY_CHARS);
            iconPath = clampChars(iconPath == null ? "" : iconPath, 192);
            primaryAction = primaryAction == null ? Action.PREVIEW : primaryAction;
            disabledReasonKey = clampChars(disabledReasonKey == null ? "" : disabledReasonKey, MAX_KEY_CHARS);
            spellSummaries = spellSummaries == null ? List.of()
                    : List.copyOf(spellSummaries.subList(0, Math.min(spellSummaries.size(), MAX_SPELL_SUMMARIES)));
        }

        public void write(FriendlyByteBuf buf) {
            writeBoundedString(buf, id, MAX_KEY_CHARS);
            writeBoundedString(buf, titleKey, MAX_KEY_CHARS);
            writeBoundedString(buf, subtitleKey, MAX_KEY_CHARS);
            writeBoundedString(buf, iconPath, 192);
            buf.writeEnum(primaryAction);
            int flags = (enabled ? 1 : 0) | (highlighted ? 2 : 0) | (learnedOrActive ? 4 : 0) | (demonstrated ? 8 : 0);
            buf.writeByte(flags);
            writeBoundedString(buf, disabledReasonKey, MAX_KEY_CHARS);
            buf.writeVarInt(spellSummaries.size());
            for (String s : spellSummaries) {
                writeBoundedString(buf, s, MAX_NAME_CHARS);
            }
        }

        public static RowDto read(FriendlyByteBuf buf) {
            String id = readBoundedString(buf, MAX_KEY_CHARS);
            String titleKey = readBoundedString(buf, MAX_KEY_CHARS);
            String subtitleKey = readBoundedString(buf, MAX_KEY_CHARS);
            String iconPath = readBoundedString(buf, 192);
            Action primary = buf.readEnum(Action.class);
            int flags = buf.readUnsignedByte();
            String disabled = readBoundedString(buf, MAX_KEY_CHARS);
            int count = Math.min(MAX_SPELL_SUMMARIES, Math.max(0, buf.readVarInt()));
            List<String> spells = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                spells.add(readBoundedString(buf, MAX_NAME_CHARS));
            }
            return new RowDto(id, titleKey, subtitleKey, iconPath, primary,
                    (flags & 1) != 0, (flags & 2) != 0, (flags & 4) != 0, (flags & 8) != 0,
                    disabled, spells);
        }
    }

    /** Server-computed before/after preview shown on the Confirm page (never trusted back from client). */
    public record PreviewDto(
            Action confirmAction,
            String targetActionId,
            int count,
            String headingKey,
            String beforeKey,
            String afterKey,
            String costKey,
            String warningKey,
            int durationTicks
    ) {
        public PreviewDto {
            confirmAction = confirmAction == null ? Action.CLOSE : confirmAction;
            targetActionId = clampChars(targetActionId == null ? "" : targetActionId, MAX_KEY_CHARS);
            count = Math.max(0, Math.min(MAX_SUPPLY_COUNT, count));
            headingKey = clampChars(headingKey == null ? "" : headingKey, MAX_KEY_CHARS);
            beforeKey = clampChars(beforeKey == null ? "" : beforeKey, MAX_KEY_CHARS);
            afterKey = clampChars(afterKey == null ? "" : afterKey, MAX_KEY_CHARS);
            costKey = clampChars(costKey == null ? "" : costKey, MAX_KEY_CHARS);
            warningKey = clampChars(warningKey == null ? "" : warningKey, MAX_KEY_CHARS);
            durationTicks = Math.max(0, Math.min(24_000, durationTicks));
        }

        public void write(FriendlyByteBuf buf) {
            buf.writeEnum(confirmAction);
            writeBoundedString(buf, targetActionId, MAX_KEY_CHARS);
            buf.writeVarInt(count);
            writeBoundedString(buf, headingKey, MAX_KEY_CHARS);
            writeBoundedString(buf, beforeKey, MAX_KEY_CHARS);
            writeBoundedString(buf, afterKey, MAX_KEY_CHARS);
            writeBoundedString(buf, costKey, MAX_KEY_CHARS);
            writeBoundedString(buf, warningKey, MAX_KEY_CHARS);
            buf.writeVarInt(durationTicks);
        }

        public static PreviewDto read(FriendlyByteBuf buf) {
            Action act = buf.readEnum(Action.class);
            String tid = readBoundedString(buf, MAX_KEY_CHARS);
            int cnt = Math.max(0, Math.min(MAX_SUPPLY_COUNT, buf.readVarInt()));
            String head = readBoundedString(buf, MAX_KEY_CHARS);
            String before = readBoundedString(buf, MAX_KEY_CHARS);
            String after = readBoundedString(buf, MAX_KEY_CHARS);
            String cost = readBoundedString(buf, MAX_KEY_CHARS);
            String warn = readBoundedString(buf, MAX_KEY_CHARS);
            int dur = Math.max(0, Math.min(24_000, buf.readVarInt()));
            return new PreviewDto(act, tid, cnt, head, before, after, cost, warn, dur);
        }
    }

    /** Complete display snapshot for one School Tome page (strictly bounded under 16 KiB). */
    public record TomeDto(
            Page page,
            int pageIndex,
            int totalPages,
            String subjectName,
            String roleKey,
            String sourceKey,
            String schoolDisplay,
            String likelyActionKey,
            String currentLessonKey,
            boolean lessonDemonstrated,
            int wrapsStored,
            int wrapsCap,
            int manaCurrent,
            int manaMax,
            int longestCooldownSeconds,
            String statusReasonKey,
            List<String> statusReasonArgs,
            String speechLineKey,
            int capabilityBits,
            List<RowDto> rows,
            PreviewDto preview,
            long progressEndTick,
            String progressLabelKey
    ) {
        public TomeDto {
            page = page == null ? Page.FIELD_NOTES : page;
            pageIndex = Math.max(0, Math.min(MAX_PAGE_INDEX, pageIndex));
            totalPages = Math.max(1, Math.min(MAX_PAGE_INDEX + 1, totalPages));
            subjectName = clampChars(subjectName == null ? "" : subjectName, MAX_NAME_CHARS);
            roleKey = clampChars(roleKey == null ? "" : roleKey, MAX_KEY_CHARS);
            sourceKey = clampChars(sourceKey == null ? "" : sourceKey, MAX_KEY_CHARS);
            schoolDisplay = clampChars(schoolDisplay == null ? "" : schoolDisplay, MAX_NAME_CHARS);
            likelyActionKey = clampChars(likelyActionKey == null ? "" : likelyActionKey, MAX_KEY_CHARS);
            currentLessonKey = clampChars(currentLessonKey == null ? "" : currentLessonKey, MAX_KEY_CHARS);
            statusReasonKey = clampChars(statusReasonKey == null ? "" : statusReasonKey, MAX_KEY_CHARS);
            statusReasonArgs = statusReasonArgs == null ? List.of()
                    : List.copyOf(statusReasonArgs.subList(0, Math.min(statusReasonArgs.size(), MAX_REASON_ARGS)));
            speechLineKey = clampChars(speechLineKey == null ? "" : speechLineKey, MAX_KEY_CHARS);
            rows = rows == null ? List.of()
                    : List.copyOf(rows.subList(0, Math.min(rows.size(), MAX_ROWS_PER_PAGE)));
            progressLabelKey = clampChars(progressLabelKey == null ? "" : progressLabelKey, MAX_KEY_CHARS);
        }

        public void write(FriendlyByteBuf buf) {
            buf.writeEnum(page);
            buf.writeVarInt(pageIndex);
            buf.writeVarInt(totalPages);
            writeBoundedString(buf, subjectName, MAX_NAME_CHARS);
            writeBoundedString(buf, roleKey, MAX_KEY_CHARS);
            writeBoundedString(buf, sourceKey, MAX_KEY_CHARS);
            writeBoundedString(buf, schoolDisplay, MAX_NAME_CHARS);
            writeBoundedString(buf, likelyActionKey, MAX_KEY_CHARS);
            writeBoundedString(buf, currentLessonKey, MAX_KEY_CHARS);
            buf.writeBoolean(lessonDemonstrated);
            buf.writeVarInt(wrapsStored);
            buf.writeVarInt(wrapsCap);
            buf.writeVarInt(manaCurrent);
            buf.writeVarInt(manaMax);
            buf.writeVarInt(longestCooldownSeconds);
            writeBoundedString(buf, statusReasonKey, MAX_KEY_CHARS);
            buf.writeVarInt(statusReasonArgs.size());
            for (String arg : statusReasonArgs) {
                writeBoundedString(buf, arg, MAX_NAME_CHARS);
            }
            writeBoundedString(buf, speechLineKey, MAX_KEY_CHARS);
            buf.writeInt(capabilityBits);
            buf.writeVarInt(rows.size());
            for (RowDto row : rows) {
                row.write(buf);
            }
            buf.writeBoolean(preview != null);
            if (preview != null) {
                preview.write(buf);
            }
            buf.writeVarLong(progressEndTick);
            writeBoundedString(buf, progressLabelKey, MAX_KEY_CHARS);
        }

        public static TomeDto read(FriendlyByteBuf buf) {
            if (buf.readableBytes() > MAX_S2C_BYTES) {
                throw new IllegalArgumentException("S2C TomeDto exceeds 16 KiB limit");
            }
            Page page = buf.readEnum(Page.class);
            int pageIndex = Math.max(0, Math.min(MAX_PAGE_INDEX, buf.readVarInt()));
            int totalPages = Math.max(1, Math.min(MAX_PAGE_INDEX + 1, buf.readVarInt()));
            String subjectName = readBoundedString(buf, MAX_NAME_CHARS);
            String roleKey = readBoundedString(buf, MAX_KEY_CHARS);
            String sourceKey = readBoundedString(buf, MAX_KEY_CHARS);
            String schoolDisplay = readBoundedString(buf, MAX_NAME_CHARS);
            String likelyActionKey = readBoundedString(buf, MAX_KEY_CHARS);
            String currentLessonKey = readBoundedString(buf, MAX_KEY_CHARS);
            boolean demo = buf.readBoolean();
            int wrapsStored = buf.readVarInt();
            int wrapsCap = buf.readVarInt();
            int manaCur = buf.readVarInt();
            int manaMax = buf.readVarInt();
            int cdSec = buf.readVarInt();
            String statusKey = readBoundedString(buf, MAX_KEY_CHARS);
            int argCount = Math.min(MAX_REASON_ARGS, Math.max(0, buf.readVarInt()));
            List<String> args = new ArrayList<>(argCount);
            for (int i = 0; i < argCount; i++) {
                args.add(readBoundedString(buf, MAX_NAME_CHARS));
            }
            String speech = readBoundedString(buf, MAX_KEY_CHARS);
            int capBits = buf.readInt();
            int rowCount = Math.min(MAX_ROWS_PER_PAGE, Math.max(0, buf.readVarInt()));
            List<RowDto> rows = new ArrayList<>(rowCount);
            for (int i = 0; i < rowCount; i++) {
                rows.add(RowDto.read(buf));
            }
            PreviewDto preview = buf.readBoolean() ? PreviewDto.read(buf) : null;
            long progressEnd = buf.readVarLong();
            String progressLabel = readBoundedString(buf, MAX_KEY_CHARS);
            return new TomeDto(page, pageIndex, totalPages, subjectName, roleKey, sourceKey,
                    schoolDisplay, likelyActionKey, currentLessonKey, demo, wrapsStored, wrapsCap,
                    manaCur, manaMax, cdSec, statusKey, args, speech, capBits, rows, preview,
                    progressEnd, progressLabel);
        }
    }

    public static String clampChars(String s, int maxChars) {
        if (s == null) return "";
        return s.length() <= maxChars ? s : s.substring(0, maxChars);
    }

    public static void writeBoundedString(FriendlyByteBuf buf, String s, int maxChars) {
        buf.writeUtf(clampChars(s, maxChars), maxChars);
    }

    public static String readBoundedString(FriendlyByteBuf buf, int maxChars) {
        return buf.readUtf(maxChars);
    }

    public static void writeBoundedUtf8Bytes(FriendlyByteBuf buf, String s, int maxBytes) {
        String safe = s == null ? "" : s;
        byte[] bytes = safe.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > maxBytes) {
            int cut = Math.max(0, maxBytes);
            while (cut > 0 && (bytes[cut] & 0xC0) == 0x80) {
                cut--;
            }
            safe = new String(bytes, 0, cut, StandardCharsets.UTF_8);
        }
        buf.writeUtf(safe, maxBytes);
    }
}
