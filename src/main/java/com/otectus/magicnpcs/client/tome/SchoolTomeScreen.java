package com.otectus.magicnpcs.client.tome;

import com.otectus.magicnpcs.MagicNpcs;
import com.otectus.magicnpcs.config.MagicNpcsConfig;
import com.otectus.magicnpcs.network.OpenTomePacket;
import com.otectus.magicnpcs.network.TomeActionPacket;
import com.otectus.magicnpcs.network.TomeChannel;
import com.otectus.magicnpcs.network.TomeProtocol;
import com.otectus.magicnpcs.network.TomeResultPacket;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvents;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Physical-client parchment School Tome interface (§5 R06, §10 R15).
 *
 * <p>Contract:
 * <ul>
 *   <li>Centered 288&times;190 panel clamped to {@code screen - 8 px} per side;</li>
 *   <li>Automatic compact stacked layout below 260 usable width or 180 height, or when
 *       {@code presentation.compact} is enabled;</li>
 *   <li>Minimum 20 px control height, full Tab / Shift+Tab / Arrow / Enter / Escape navigation,
 *       narratable disabled reasons, high-contrast mode, reduced-motion mode;</li>
 *   <li>Never pauses an integrated server ({@link #isPauseScreen()} = false);</li>
 *   <li>Never debits client items or mutates state locally — every action sends one authenticated
 *       {@link TomeActionPacket} and renders only server-returned permissions and DTOs.</li>
 * </ul>
 */
public final class SchoolTomeScreen extends Screen {

    private static final ResourceLocation PANEL_TEX =
            new ResourceLocation(MagicNpcs.MODID, "textures/gui/tome/panel.png");
    private static final ResourceLocation ICON_TEACH =
            new ResourceLocation(MagicNpcs.MODID, "textures/gui/tome/teach.png");
    private static final ResourceLocation ICON_LEARNED =
            new ResourceLocation(MagicNpcs.MODID, "textures/gui/tome/learned.png");
    private static final ResourceLocation ICON_LOCKED =
            new ResourceLocation(MagicNpcs.MODID, "textures/gui/tome/locked.png");
    private static final ResourceLocation ICON_PAUSED =
            new ResourceLocation(MagicNpcs.MODID, "textures/gui/tome/paused.png");
    private static final ResourceLocation ICON_SUPPLY =
            new ResourceLocation(MagicNpcs.MODID, "textures/gui/tome/supply.png");
    private static final ResourceLocation ICON_CLOCK =
            new ResourceLocation(MagicNpcs.MODID, "textures/gui/tome/clock.png");

    private static final int IDEAL_W = 288;
    private static final int IDEAL_H = 190;
    private static final int MARGIN = 8;

    private UUID token;
    private UUID actorUuid;
    private long catalogEpoch;
    private long actorRevision;
    private long lastServerGameTime;
    private long syncedClientTick;
    private int sequence;
    private TomeProtocol.TomeDto dto;
    private Component bannerMessage = Component.empty();
    private long progressEndTick;
    private boolean sentClose;
    private int selectedRowIndex = -1;
    private int rowScrollOffset = 0;

    private int panelLeft;
    private int panelTop;
    private int panelW;
    private int panelH;
    private boolean compactLayout;
    private final List<Button> rowButtons = new ArrayList<>();
    private final List<TomeProtocol.RowDto> renderedRows = new ArrayList<>();

    public SchoolTomeScreen(OpenTomePacket pkt) {
        super(Component.translatable("item.magicnpcs.school_tome"));
        applyOpen(pkt);
    }

    public boolean matchesToken(UUID other) {
        return token != null && token.equals(other);
    }

    public void applyOpen(OpenTomePacket pkt) {
        this.token = pkt.token();
        this.actorUuid = pkt.actorUuid();
        this.catalogEpoch = pkt.catalogEpoch();
        this.actorRevision = pkt.actorRevision();
        this.lastServerGameTime = pkt.serverGameTime();
        this.syncedClientTick = currentClientTick();
        this.dto = pkt.dto();
        this.progressEndTick = pkt.dto().progressEndTick();
        this.bannerMessage = Component.empty();
        this.selectedRowIndex = findInitialSelectedRow();
        this.rowScrollOffset = 0;
        if (this.minecraft != null) {
            rebuildWidgets();
        }
    }

    public void applyResult(TomeResultPacket pkt) {
        if (pkt.sequence() < this.sequence && pkt.code() != TomeProtocol.ResultCode.COMPLETED
                && pkt.code() != TomeProtocol.ResultCode.CANCELLED) {
            return;
        }
        this.catalogEpoch = pkt.catalogEpoch();
        this.actorRevision = pkt.actorRevision();
        this.lastServerGameTime = pkt.serverGameTime();
        this.syncedClientTick = currentClientTick();
        this.progressEndTick = pkt.progressEndTick();
        if (pkt.messageKey() != null && !pkt.messageKey().isEmpty()) {
            this.bannerMessage = TomeClientHandler.formatMessage(pkt.messageKey(), pkt.messageArgs());
        }
        if (pkt.updatedDto() != null) {
            String prevSelectedId = currentSelectedRowId();
            this.dto = pkt.updatedDto();
            // Retain previously selected row if still present (§10 R15).
            this.selectedRowIndex = findRowById(prevSelectedId);
            if (this.selectedRowIndex < 0) {
                this.selectedRowIndex = findInitialSelectedRow();
            }
            if (this.minecraft != null) {
                rebuildWidgets();
            }
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false; // §10 R15: never pause an integrated server.
    }

    @Override
    protected void init() {
        super.init();
        rowButtons.clear();
        renderedRows.clear();
        int usableW = Math.max(160, this.width - MARGIN * 2);
        int usableH = Math.max(140, this.height - MARGIN * 2);
        this.panelW = Math.min(IDEAL_W, usableW);
        this.panelH = Math.min(IDEAL_H, usableH);
        this.panelLeft = (this.width - this.panelW) / 2;
        this.panelTop = (this.height - this.panelH) / 2;
        this.compactLayout = usableW < 260 || usableH < 180 || MagicNpcsConfig.clientCompact();

        if (dto == null) {
            return;
        }
        switch (dto.page()) {
            case FIELD_NOTES -> initFieldNotes();
            case INSPECT -> initInspect();
            case SCHOOLS, LESSONS -> initPagedList();
            case CONFIRM -> initConfirm();
        }
    }

    private void initFieldNotes() {
        int footerY = panelTop + panelH - 28;
        boolean acceptHelp = (dto.capabilityBits() & TomeProtocol.CAP_ACCEPT_HELP) != 0;

        // Accept help toggle (non-destructive informational opt-in).
        addRenderableWidget(Button.builder(
                Component.translatable(acceptHelp ? "gui.magicnpcs.accept_help.on" : "gui.magicnpcs.accept_help.off"),
                b -> sendAction(TomeProtocol.Action.OPT_IN, "", 0, dto.pageIndex()))
                .bounds(panelLeft + 10, footerY, Math.min(130, panelW / 2 - 14), 20)
                .tooltip(Tooltip.create(Component.translatable("gui.magicnpcs.accept_help.tip")))
                .build());

        addPaginationButtons(footerY);
        addListRowWidgets(panelTop + 44, footerY - 6);
    }

    private void initInspect() {
        int footerY = panelTop + panelH - 28;
        int caps = dto.capabilityBits();
        int btnX = panelLeft + 10;
        boolean showWatch = (caps & TomeProtocol.CAP_CAN_WATCH) != 0;
        int colCount = showWatch ? 3 : 2;
        int gap = 4;
        int btnW = Math.max(54, Math.min(82, (panelW - 20 - gap * (colCount - 1)) / colCount));

        Button schoolsBtn = Button.builder(Component.translatable("gui.magicnpcs.tab.schools"),
                b -> sendAction(TomeProtocol.Action.PAGE, "schools", 0, 0))
                .bounds(btnX, footerY - 24, btnW, 20).build();
        schoolsBtn.active = (caps & TomeProtocol.CAP_CAN_SCHOOLS) != 0;
        if (!schoolsBtn.active) {
            schoolsBtn.setTooltip(Tooltip.create(Component.translatable(
                    (caps & TomeProtocol.CAP_IRONS_ACTIVE) == 0 ? "message.magicnpcs.no_iron" : "gui.magicnpcs.disabled.no_edit")));
        }
        addRenderableWidget(schoolsBtn);

        Button lessonsBtn = Button.builder(Component.translatable("gui.magicnpcs.tab.lessons"),
                b -> sendAction(TomeProtocol.Action.PAGE, "lessons", 0, 0))
                .bounds(btnX + btnW + gap, footerY - 24, btnW, 20).build();
        lessonsBtn.active = (caps & TomeProtocol.CAP_CAN_LESSONS) != 0;
        if (!lessonsBtn.active) {
            lessonsBtn.setTooltip(Tooltip.create(Component.translatable("gui.magicnpcs.disabled.no_lessons")));
        }
        addRenderableWidget(lessonsBtn);

        if (showWatch) {
            addRenderableWidget(Button.builder(Component.translatable("gui.magicnpcs.action.watch"),
                    b -> sendAction(TomeProtocol.Action.WATCH, "", 0, 0))
                    .bounds(btnX + (btnW + gap) * 2, footerY - 24, btnW, 20)
                    .tooltip(Tooltip.create(Component.translatable("gui.magicnpcs.watch.tip")))
                    .build());
        }

        // Bottom row: Supply wraps (normal = 1, Shift = fill up to cap) / Remove lesson / Close.
        int x = panelLeft + 10;
        if ((caps & TomeProtocol.CAP_CAN_SUPPLY) != 0) {
            addRenderableWidget(Button.builder(Component.translatable("gui.magicnpcs.action.give_wraps"),
                    b -> sendAction(TomeProtocol.Action.PREVIEW, "supply:wrap", hasShiftDown() ? 0 : 1, 0))
                    .bounds(x, footerY, 88, 20).build());
            x += 92;
        }
        if ((caps & TomeProtocol.CAP_CAN_REMOVE_LESSON) != 0) {
            addRenderableWidget(Button.builder(Component.translatable("gui.magicnpcs.action.remove_lesson"),
                    b -> sendAction(TomeProtocol.Action.PREVIEW, "remove:lesson", 0, 0))
                    .bounds(x, footerY, 88, 20).build());
        }

        addRenderableWidget(Button.builder(Component.translatable("gui.magicnpcs.action.close"),
                b -> onClose())
                .bounds(panelLeft + panelW - 64, footerY, 54, 20).build());
    }

    private void initPagedList() {
        int footerY = panelTop + panelH - 28;
        int caps = dto.capabilityBits();

        // Back button pinned at bottom-left.
        addRenderableWidget(Button.builder(Component.translatable("gui.magicnpcs.action.back"),
                b -> sendAction(TomeProtocol.Action.INSPECT, "", 0, 0))
                .bounds(panelLeft + 10, footerY, 54, 20).build());

        if (dto.page() == TomeProtocol.Page.SCHOOLS) {
            int bx = panelLeft + 68;
            if ((caps & TomeProtocol.CAP_CAN_STOP) != 0) {
                addRenderableWidget(Button.builder(Component.translatable("gui.magicnpcs.action.stop_casting"),
                        b -> sendAction(TomeProtocol.Action.PREVIEW, "stop:cast", 0, 0))
                        .bounds(bx, footerY, 76, 20).build());
                bx += 80;
            }
            if ((caps & TomeProtocol.CAP_CAN_AUTO) != 0) {
                addRenderableWidget(Button.builder(Component.translatable("gui.magicnpcs.action.use_default"),
                        b -> sendAction(TomeProtocol.Action.PREVIEW, "auto:default", 0, 0))
                        .bounds(bx, footerY, 74, 20).build());
            }
        } else if (dto.page() == TomeProtocol.Page.LESSONS) {
            int bx = panelLeft + 68;
            if ((caps & TomeProtocol.CAP_CAN_SUPPLY) != 0) {
                addRenderableWidget(Button.builder(Component.translatable("gui.magicnpcs.action.give_wraps"),
                        b -> sendAction(TomeProtocol.Action.PREVIEW, "supply:wrap", hasShiftDown() ? 0 : 1, 0))
                        .bounds(bx, footerY, 76, 20).build());
                bx += 80;
            }
            if ((caps & TomeProtocol.CAP_CAN_WATCH) != 0) {
                addRenderableWidget(Button.builder(Component.translatable("gui.magicnpcs.action.watch"),
                        b -> sendAction(TomeProtocol.Action.WATCH, "", 0, 0))
                        .bounds(bx, footerY, 64, 20).build());
            }
        }

        addPaginationButtons(footerY);
        addListRowWidgets(panelTop + 34, footerY - 6);
    }

    private void initConfirm() {
        int footerY = panelTop + panelH - 28;
        TomeProtocol.PreviewDto p = dto.preview();
        // §10 R15: default focus is informational / Back, never destructive!
        Button backBtn = Button.builder(Component.translatable("gui.magicnpcs.action.back"),
                b -> sendAction(actorUuid == null ? TomeProtocol.Action.PAGE : TomeProtocol.Action.INSPECT,
                        actorUuid == null ? "field_notes" : "", 0, 0))
                .bounds(panelLeft + 12, footerY, 80, 20).build();
        addRenderableWidget(backBtn);
        setInitialFocus(backBtn);

        if (p != null) {
            addRenderableWidget(Button.builder(Component.translatable("gui.magicnpcs.action.confirm"),
                    b -> sendAction(p.confirmAction(), p.targetActionId(), p.count(), 0))
                    .bounds(panelLeft + panelW - 92, footerY, 80, 20).build());
        }
    }

    private void addListRowWidgets(int topY, int bottomY) {
        List<TomeProtocol.RowDto> rows = dto.rows();
        int rowHeight = 22;
        int visibleSlots = Math.max(1, (bottomY - topY) / rowHeight);
        rowScrollOffset = Math.max(0, Math.min(rowScrollOffset, Math.max(0, rows.size() - visibleSlots)));

        int y = topY;
        int iconColW = 18;
        int rowW = panelW - 24 - iconColW;
        for (int i = rowScrollOffset; i < rows.size() && (i - rowScrollOffset) < visibleSlots; i++) {
            final int rowIdx = i;
            TomeProtocol.RowDto row = rows.get(i);
            Component label = Component.translatable(row.titleKey());
            if (row.highlighted()) {
                label = Component.literal("▸ ").append(label);
            } else if (row.demonstrated()) {
                label = Component.literal("★ ").append(label);
            } else if (row.learnedOrActive()) {
                label = Component.literal("✓ ").append(label);
            }
            Button btn = Button.builder(label, b -> {
                selectedRowIndex = rowIdx;
                if (row.enabled()) {
                    sendAction(row.primaryAction(), row.id(), 0, dto.pageIndex());
                }
            }).bounds(panelLeft + 12 + iconColW, y, rowW, 20).build();

            btn.active = row.enabled();
            if (!row.enabled() && !row.disabledReasonKey().isEmpty()) {
                Component tip = Component.translatable(row.disabledReasonKey());
                if (!row.spellSummaries().isEmpty()) {
                    Component list = Component.empty();
                    for (int s = 0; s < row.spellSummaries().size(); s++) {
                        if (s > 0) list = list.copy().append(", ");
                        list = list.copy().append(prettyKeyOrLiteral(row.spellSummaries().get(s)));
                    }
                    tip = tip.copy().append("\n").append(list);
                }
                btn.setTooltip(Tooltip.create(tip));
            } else if (!row.spellSummaries().isEmpty()) {
                btn.setTooltip(Tooltip.create(Component.literal(String.join(", ", row.spellSummaries()))));
            } else if (!row.subtitleKey().isEmpty()) {
                btn.setTooltip(Tooltip.create(Component.translatable(row.subtitleKey())));
            }
            rowButtons.add(btn);
            renderedRows.add(row);
            addRenderableWidget(btn);
            y += rowHeight;
        }
    }

    private void addPaginationButtons(int footerY) {
        if (dto.totalPages() <= 1) {
            return;
        }
        int right = panelLeft + panelW - 10;
        Button nextBtn = Button.builder(Component.literal(">"),
                b -> sendAction(TomeProtocol.Action.PAGE, pageName(dto.page()), 0,
                        Math.min(dto.totalPages() - 1, dto.pageIndex() + 1)))
                .bounds(right - 22, footerY, 22, 20).build();
        nextBtn.active = dto.pageIndex() + 1 < dto.totalPages();
        addRenderableWidget(nextBtn);

        Button prevBtn = Button.builder(Component.literal("<"),
                b -> sendAction(TomeProtocol.Action.PAGE, pageName(dto.page()), 0,
                        Math.max(0, dto.pageIndex() - 1)))
                .bounds(right - 48, footerY, 22, 20).build();
        prevBtn.active = dto.pageIndex() > 0;
        addRenderableWidget(prevBtn);
    }

    @Override
    public void render(GuiGraphics gg, int mouseX, int mouseY, float partialTick) {
        renderBackground(gg);
        boolean highContrast = MagicNpcsConfig.clientHighContrast();
        if (highContrast) {
            gg.fill(panelLeft, panelTop, panelLeft + panelW, panelTop + panelH, 0xFF101014);
            gg.renderOutline(panelLeft, panelTop, panelW, panelH, 0xFFFFFFFF);
        } else {
            drawNineSlicePanel(gg, panelLeft, panelTop, panelW, panelH);
        }

        int ink = highContrast ? 0xFFFFFFFF : 0xFF2B1E12;
        int mutedInk = highContrast ? 0xFFCCCCCC : 0xFF5C4734;
        int accentInk = highContrast ? 0xFFFFE066 : 0xFF1E5A5A;

        if (dto != null) {
            renderHeader(gg, ink, mutedInk, accentInk);
            switch (dto.page()) {
                case FIELD_NOTES -> renderFieldNotesText(gg, ink, mutedInk);
                case INSPECT -> renderInspectBody(gg, ink, mutedInk, accentInk);
                case CONFIRM -> renderConfirmBody(gg, ink, mutedInk, accentInk);
                default -> renderListHints(gg, mutedInk);
            }
            renderProgressBar(gg, ink, accentInk);
            if (!bannerMessage.getString().isEmpty()) {
                gg.drawString(this.font, bannerMessage, panelLeft + 12, panelTop + panelH - 39, accentInk, false);
            }
        }
        super.render(gg, mouseX, mouseY, partialTick);
        renderRowIcons(gg);
    }

    private void renderRowIcons(GuiGraphics gg) {
        int count = Math.min(rowButtons.size(), renderedRows.size());
        for (int i = 0; i < count; i++) {
            Button btn = rowButtons.get(i);
            TomeProtocol.RowDto row = renderedRows.get(i);
            ResourceLocation tex = ResourceLocation.tryParse(row.iconPath());
            if (tex == null) {
                tex = row.enabled() ? ICON_TEACH : ICON_LOCKED;
            }
            gg.blit(tex, panelLeft + 12, btn.getY() + 2, 0, 0, 16, 16, 16, 16);
        }
    }

    private void renderHeader(GuiGraphics gg, int ink, int mutedInk, int accentInk) {
        Component title = dto.page() == TomeProtocol.Page.FIELD_NOTES
                ? Component.translatable("gui.magicnpcs.field_notes")
                : Component.literal(dto.subjectName());
        gg.drawString(this.font, title, panelLeft + 12, panelTop + 10, ink, false);
        if (!dto.roleKey().isEmpty()) {
            Component role = Component.translatable(dto.roleKey());
            int rw = this.font.width(role);
            gg.drawString(this.font, role, panelLeft + panelW - 12 - rw, panelTop + 10, mutedInk, false);
        }
        gg.fill(panelLeft + 10, panelTop + 22, panelLeft + panelW - 10, panelTop + 23, accentInk);
    }

    private void renderFieldNotesText(GuiGraphics gg, int ink, int mutedInk) {
        if (!dto.statusReasonKey().isEmpty() && MagicNpcsConfig.clientShowHints()) {
            gg.drawWordWrap(this.font, Component.translatable(dto.statusReasonKey()),
                    panelLeft + 12, panelTop + 26, panelW - 24, mutedInk);
        }
    }

    private void renderInspectBody(GuiGraphics gg, int ink, int mutedInk, int accentInk) {
        int y = panelTop + 28;
        int x = panelLeft + 12;
        int w = panelW - 24;

        if (!dto.speechLineKey().isEmpty()) {
            gg.drawWordWrap(this.font, Component.literal("“").append(Component.translatable(dto.speechLineKey())).append("”"),
                    x, y, w, accentInk);
            y += 18;
        }
        if (!dto.sourceKey().isEmpty()) {
            Component srcLine = Component.translatable("gui.magicnpcs.label.source",
                    Component.translatable(dto.sourceKey()));
            gg.drawString(this.font, srcLine, x, y, ink, false);
            y += 12;
        }
        if (!dto.schoolDisplay().isEmpty()) {
            Component scComp = dto.schoolDisplay().contains(".")
                    ? Component.translatable(dto.schoolDisplay()) : Component.literal(dto.schoolDisplay());
            gg.drawString(this.font, Component.translatable("gui.magicnpcs.label.school", scComp), x, y, ink, false);
            y += 12;
        }
        if (!dto.currentLessonKey().isEmpty()) {
            ResourceLocation statusIcon = dto.lessonDemonstrated() ? ICON_LEARNED : ICON_TEACH;
            gg.blit(statusIcon, x, y - 2, 0, 0, 12, 12, 16, 16);
            gg.drawString(this.font, Component.translatable("gui.magicnpcs.label.lesson",
                    Component.translatable(dto.currentLessonKey())), x + 15, y, ink, false);
            y += 14;
        }
        if (dto.wrapsCap() > 0 && (dto.wrapsStored() > 0 || (dto.capabilityBits() & TomeProtocol.CAP_CAN_SUPPLY) != 0)) {
            gg.blit(ICON_SUPPLY, x, y - 2, 0, 0, 12, 12, 16, 16);
            gg.drawString(this.font, Component.translatable("gui.magicnpcs.label.wraps",
                    dto.wrapsStored(), dto.wrapsCap()), x + 15, y, ink, false);
            y += 14;
        }
        if (dto.manaMax() > 0) {
            String extra = dto.longestCooldownSeconds() > 0
                    ? " · " + dto.longestCooldownSeconds() + "s" : "";
            gg.drawString(this.font, Component.translatable("gui.magicnpcs.label.mana",
                    dto.manaCurrent(), dto.manaMax()).append(extra), x, y, mutedInk, false);
            y += 12;
        }
        if (!dto.statusReasonKey().isEmpty()) {
            gg.drawWordWrap(this.font, TomeClientHandler.formatMessage(dto.statusReasonKey(), dto.statusReasonArgs()),
                    x, y + 2, w, mutedInk);
        }
    }

    private void renderConfirmBody(GuiGraphics gg, int ink, int mutedInk, int accentInk) {
        TomeProtocol.PreviewDto p = dto.preview();
        if (p == null) {
            return;
        }
        int x = panelLeft + 14;
        int y = panelTop + 30;
        int w = panelW - 28;
        gg.drawString(this.font, Component.translatable(p.headingKey()), x, y, ink, false);
        y += 16;
        gg.drawString(this.font, Component.translatable("gui.magicnpcs.preview.before",
                prettyKeyOrLiteral(p.beforeKey())), x, y, mutedInk, false);
        y += 13;
        gg.drawString(this.font, Component.translatable("gui.magicnpcs.preview.after",
                prettyKeyOrLiteral(p.afterKey())), x, y, accentInk, false);
        y += 16;
        Component costComp = Component.translatable(p.costKey());
        if (p.count() > 1) {
            costComp = costComp.copy().append(" × " + p.count());
        }
        gg.drawString(this.font, Component.translatable("gui.magicnpcs.preview.cost", costComp), x, y, ink, false);
        if (p.durationTicks() > 0) {
            y += 13;
            gg.blit(ICON_CLOCK, x, y - 2, 0, 0, 12, 12, 16, 16);
            int secs = Math.max(1, (p.durationTicks() + 19) / 20);
            gg.drawString(this.font, Component.translatable("gui.magicnpcs.preview.duration", secs),
                    x + 15, y, mutedInk, false);
        }
        if (!p.warningKey().isEmpty()) {
            y += 16;
            gg.drawWordWrap(this.font, Component.translatable(p.warningKey()), x, y, w, 0xFF9E2A2B);
        }
    }

    private void renderListHints(GuiGraphics gg, int mutedInk) {
        if (dto.rows().isEmpty()) {
            gg.drawString(this.font, Component.translatable("gui.magicnpcs.empty_list"),
                    panelLeft + 14, panelTop + 42, mutedInk, false);
        }
    }

    private void renderProgressBar(GuiGraphics gg, int ink, int accentInk) {
        if (progressEndTick <= 0L) {
            return;
        }
        long elapsed = Math.max(0L, currentClientTick() - syncedClientTick);
        long estServerNow = lastServerGameTime + elapsed;
        long remTicks = Math.max(0L, progressEndTick - estServerNow);
        if (remTicks <= 0L) {
            return;
        }
        int secs = (int) ((remTicks + 19L) / 20L);
        String labelKey = dto.progressLabelKey().isEmpty() ? "gui.magicnpcs.progress.active" : dto.progressLabelKey();
        Component text = Component.translatable(labelKey, secs);
        if (!MagicNpcsConfig.clientReducedMotion()) {
            int dots = (int) ((estServerNow / 8L) % 4L);
            text = text.copy().append(".".repeat(dots));
        }
        gg.drawString(this.font, text, panelLeft + 12, panelTop + panelH - 50, accentInk, false);
    }

    /** Draw 9-sliced 64x64 parchment texture with 8px stitched edges (§10 R15). */
    private static void drawNineSlicePanel(GuiGraphics gg, int x, int y, int w, int h) {
        int b = 8;
        int innerW = Math.max(0, w - b * 2);
        int innerH = Math.max(0, h - b * 2);
        // Corners
        gg.blit(PANEL_TEX, x, y, 0, 0, b, b, 64, 64);
        gg.blit(PANEL_TEX, x + w - b, y, 56, 0, b, b, 64, 64);
        gg.blit(PANEL_TEX, x, y + h - b, 0, 56, b, b, 64, 64);
        gg.blit(PANEL_TEX, x + w - b, y + h - b, 56, 56, b, b, 64, 64);
        // Edges & center stretched from 48x48 core
        gg.blit(PANEL_TEX, x + b, y, innerW, b, 8, 0, 48, b, 64, 64);
        gg.blit(PANEL_TEX, x + b, y + h - b, innerW, b, 8, 56, 48, b, 64, 64);
        gg.blit(PANEL_TEX, x, y + b, b, innerH, 0, 8, b, 48, 64, 64);
        gg.blit(PANEL_TEX, x + w - b, y + b, b, innerH, 56, 8, b, 48, 64, 64);
        gg.blit(PANEL_TEX, x + b, y + b, innerW, innerH, 8, 8, 48, 48, 64, 64);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            if (dto != null && dto.page() == TomeProtocol.Page.CONFIRM) {
                sendAction(actorUuid == null ? TomeProtocol.Action.PAGE : TomeProtocol.Action.INSPECT,
                        actorUuid == null ? "field_notes" : "", 0, 0);
                return true;
            }
            if (dto != null && (dto.page() == TomeProtocol.Page.SCHOOLS || dto.page() == TomeProtocol.Page.LESSONS)) {
                sendAction(TomeProtocol.Action.INSPECT, "", 0, 0);
                return true;
            }
            onClose();
            return true;
        }
        if (!rowButtons.isEmpty() && (keyCode == GLFW.GLFW_KEY_DOWN || keyCode == GLFW.GLFW_KEY_UP)) {
            int dir = keyCode == GLFW.GLFW_KEY_DOWN ? 1 : -1;
            int next = Math.max(0, Math.min(rowButtons.size() - 1, Math.max(0, selectedRowIndex - rowScrollOffset) + dir));
            setFocused(rowButtons.get(next));
            selectedRowIndex = rowScrollOffset + next;
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public void onClose() {
        if (!sentClose && token != null) {
            sentClose = true;
            TomeChannel.sendToServer(new TomeActionPacket(
                    token, ++sequence, catalogEpoch, actorRevision, TomeProtocol.Action.CLOSE, "", 0, 0));
        }
        super.onClose();
    }

    private void sendAction(TomeProtocol.Action action, String targetId, int count, int pageIndex) {
        if (token == null) {
            return;
        }
        playClickSound();
        TomeChannel.sendToServer(new TomeActionPacket(
                token, ++sequence, catalogEpoch, actorRevision, action, targetId, count, pageIndex));
    }

    private void playClickSound() {
        float vol = (float) Math.max(0.0D, Math.min(1.0D, MagicNpcsConfig.clientVolumeScalar() * 0.7D));
        if (vol > 0.001F && this.minecraft != null) {
            this.minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK.value(), 1.0F, vol));
        }
    }

    private int findInitialSelectedRow() {
        if (dto == null || dto.rows().isEmpty()) return -1;
        for (int i = 0; i < dto.rows().size(); i++) {
            if (dto.rows().get(i).highlighted()) return i;
        }
        return 0;
    }

    private String currentSelectedRowId() {
        if (dto == null || selectedRowIndex < 0 || selectedRowIndex >= dto.rows().size()) return null;
        return dto.rows().get(selectedRowIndex).id();
    }

    private int findRowById(String id) {
        if (id == null || dto == null) return -1;
        for (int i = 0; i < dto.rows().size(); i++) {
            if (id.equals(dto.rows().get(i).id())) return i;
        }
        return -1;
    }

    private static Component prettyKeyOrLiteral(String raw) {
        if (raw == null || raw.isEmpty()) return Component.empty();
        if (raw.startsWith("gui.") || raw.startsWith("lesson.") || raw.startsWith("message.")
                || raw.startsWith("school.") || raw.startsWith("item.") || raw.startsWith("role.")) {
            return Component.translatable(raw);
        }
        return Component.literal(raw);
    }

    private static String pageName(TomeProtocol.Page p) {
        return p == null ? "inspect" : p.name().toLowerCase(java.util.Locale.ROOT);
    }

    private static long currentClientTick() {
        Minecraft mc = Minecraft.getInstance();
        return (mc != null && mc.level != null) ? mc.level.getGameTime() : 0L;
    }
}
