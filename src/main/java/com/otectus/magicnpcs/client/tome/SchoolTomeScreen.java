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
            ResourceLocation.fromNamespaceAndPath(MagicNpcs.MODID, "textures/gui/tome/panel.png");
    private static final ResourceLocation ICON_TEACH =
            ResourceLocation.fromNamespaceAndPath(MagicNpcs.MODID, "textures/gui/tome/teach.png");
    private static final ResourceLocation ICON_LEARNED =
            ResourceLocation.fromNamespaceAndPath(MagicNpcs.MODID, "textures/gui/tome/learned.png");
    private static final ResourceLocation ICON_LOCKED =
            ResourceLocation.fromNamespaceAndPath(MagicNpcs.MODID, "textures/gui/tome/locked.png");
    private static final ResourceLocation ICON_PAUSED =
            ResourceLocation.fromNamespaceAndPath(MagicNpcs.MODID, "textures/gui/tome/paused.png");
    private static final ResourceLocation ICON_SUPPLY =
            ResourceLocation.fromNamespaceAndPath(MagicNpcs.MODID, "textures/gui/tome/supply.png");
    private static final ResourceLocation ICON_CLOCK =
            ResourceLocation.fromNamespaceAndPath(MagicNpcs.MODID, "textures/gui/tome/clock.png");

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
    private int lastVisibleSlots = 5;
    private int listTopY;
    private int listBottomY;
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
        boolean statusChanged = this.progressEndTick != pkt.progressEndTick();
        this.progressEndTick = pkt.progressEndTick();
        if (pkt.code() == TomeProtocol.ResultCode.STARTED_PROGRESS) {
            if (!this.bannerMessage.getString().isEmpty()) {
                statusChanged = true;
            }
            this.bannerMessage = Component.empty();
        } else if (pkt.messageKey() != null && !pkt.messageKey().isEmpty()) {
            this.bannerMessage = TomeClientHandler.formatMessage(pkt.messageKey(), pkt.messageArgs());
            statusChanged = true;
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
        } else if (statusChanged && this.minecraft != null) {
            rebuildWidgets();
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
        int btnH = compactLayout ? 17 : 20;
        int footerY = panelTop + panelH - (compactLayout ? 24 : 28);
        boolean acceptHelp = (dto.capabilityBits() & TomeProtocol.CAP_ACCEPT_HELP) != 0;
        int pageReserve = dto.totalPages() > 1 ? 54 : 0;

        // Accept help toggle (non-destructive informational opt-in).
        addRenderableWidget(Button.builder(
                Component.translatable(acceptHelp ? "gui.magicnpcs.accept_help.on" : "gui.magicnpcs.accept_help.off"),
                b -> sendAction(TomeProtocol.Action.OPT_IN, "", 0, dto.pageIndex()))
                .bounds(panelLeft + 10, footerY, Math.max(60, Math.min(130, panelW - 24 - pageReserve)), btnH)
                .tooltip(Tooltip.create(Component.translatable("gui.magicnpcs.accept_help.tip")))
                .build());

        addPaginationButtons(footerY, btnH);
        int topY = panelTop + (compactLayout ? 38 : 44);
        addListRowWidgets(topY, footerY - 4 - bottomStatusReserve());
    }

    private void initInspect() {
        int btnH = compactLayout ? 17 : 20;
        int footerY = panelTop + panelH - (compactLayout ? 24 : 28);
        int upperRowY = footerY - (btnH + 4);
        int caps = dto.capabilityBits();
        int btnX = panelLeft + 10;
        boolean showWatch = (caps & TomeProtocol.CAP_CAN_WATCH) != 0;
        int colCount = showWatch ? 3 : 2;
        int gap = 4;
        int btnW = Math.max(42, Math.min(82, (panelW - 20 - gap * (colCount - 1)) / colCount));

        Button schoolsBtn = Button.builder(Component.translatable("gui.magicnpcs.tab.schools"),
                b -> sendAction(TomeProtocol.Action.PAGE, "schools", 0, 0))
                .bounds(btnX, upperRowY, btnW, btnH).build();
        schoolsBtn.active = (caps & TomeProtocol.CAP_CAN_SCHOOLS) != 0;
        if (!schoolsBtn.active) {
            schoolsBtn.setTooltip(Tooltip.create(Component.translatable(
                    (caps & TomeProtocol.CAP_IRONS_ACTIVE) == 0 ? "message.magicnpcs.no_iron" : "gui.magicnpcs.disabled.no_edit")));
        }
        addRenderableWidget(schoolsBtn);

        Button lessonsBtn = Button.builder(Component.translatable("gui.magicnpcs.tab.lessons"),
                b -> sendAction(TomeProtocol.Action.PAGE, "lessons", 0, 0))
                .bounds(btnX + btnW + gap, upperRowY, btnW, btnH).build();
        lessonsBtn.active = (caps & TomeProtocol.CAP_CAN_LESSONS) != 0;
        if (!lessonsBtn.active) {
            lessonsBtn.setTooltip(Tooltip.create(Component.translatable("gui.magicnpcs.disabled.no_lessons")));
        }
        addRenderableWidget(lessonsBtn);

        if (showWatch) {
            addRenderableWidget(Button.builder(Component.translatable("gui.magicnpcs.action.watch"),
                    b -> sendAction(TomeProtocol.Action.WATCH, "", 0, 0))
                    .bounds(btnX + (btnW + gap) * 2, upperRowY, btnW, btnH)
                    .tooltip(Tooltip.create(Component.translatable("gui.magicnpcs.watch.tip")))
                    .build());
        }

        // Bottom row: Supply wraps (normal = 1, Shift = fill up to cap) / Remove lesson / Close.
        boolean hasSupply = (caps & TomeProtocol.CAP_CAN_SUPPLY) != 0;
        boolean hasRemove = (caps & TomeProtocol.CAP_CAN_REMOVE_LESSON) != 0;
        int closeW = compactLayout ? 46 : 54;
        int actionSlots = (hasSupply ? 1 : 0) + (hasRemove ? 1 : 0);
        int actionW = actionSlots == 0 ? 0
                : Math.max(44, Math.min(88, (panelW - 20 - closeW - gap * actionSlots) / actionSlots));
        int x = panelLeft + 10;
        if (hasSupply) {
            addRenderableWidget(Button.builder(Component.translatable("gui.magicnpcs.action.give_wraps"),
                    b -> sendAction(TomeProtocol.Action.PREVIEW, "supply:wrap", hasShiftDown() ? 0 : 1, 0))
                    .bounds(x, footerY, actionW, btnH).build());
            x += actionW + gap;
        }
        if (hasRemove) {
            addRenderableWidget(Button.builder(Component.translatable("gui.magicnpcs.action.remove_lesson"),
                    b -> sendAction(TomeProtocol.Action.PREVIEW, "remove:lesson", 0, 0))
                    .bounds(x, footerY, actionW, btnH).build());
        }

        addRenderableWidget(Button.builder(Component.translatable("gui.magicnpcs.action.close"),
                b -> onClose())
                .bounds(panelLeft + panelW - 10 - closeW, footerY, closeW, btnH).build());
    }

    private void initPagedList() {
        int btnH = compactLayout ? 17 : 20;
        int footerY = panelTop + panelH - (compactLayout ? 24 : 28);
        int caps = dto.capabilityBits();
        int gap = 4;
        int pageReserve = dto.totalPages() > 1 ? 52 : 0;
        int backW = compactLayout ? 42 : 54;

        // Back button pinned at bottom-left.
        addRenderableWidget(Button.builder(Component.translatable("gui.magicnpcs.action.back"),
                b -> sendAction(TomeProtocol.Action.INSPECT, "", 0, 0))
                .bounds(panelLeft + 10, footerY, backW, btnH).build());

        int bx = panelLeft + 10 + backW + gap;
        int remainingW = Math.max(40, panelW - 20 - backW - gap - pageReserve);
        if (dto.page() == TomeProtocol.Page.SCHOOLS) {
            boolean canStop = (caps & TomeProtocol.CAP_CAN_STOP) != 0;
            boolean canAuto = (caps & TomeProtocol.CAP_CAN_AUTO) != 0;
            int count = (canStop ? 1 : 0) + (canAuto ? 1 : 0);
            int subW = count == 0 ? 0 : Math.max(38, Math.min(76, (remainingW - gap * (count - 1)) / count));
            if (canStop) {
                addRenderableWidget(Button.builder(Component.translatable("gui.magicnpcs.action.stop_casting"),
                        b -> sendAction(TomeProtocol.Action.PREVIEW, "stop:cast", 0, 0))
                        .bounds(bx, footerY, subW, btnH).build());
                bx += subW + gap;
            }
            if (canAuto) {
                addRenderableWidget(Button.builder(Component.translatable("gui.magicnpcs.action.use_default"),
                        b -> sendAction(TomeProtocol.Action.PREVIEW, "auto:default", 0, 0))
                        .bounds(bx, footerY, subW, btnH).build());
            }
        } else if (dto.page() == TomeProtocol.Page.LESSONS) {
            boolean canSupply = (caps & TomeProtocol.CAP_CAN_SUPPLY) != 0;
            boolean canWatch = (caps & TomeProtocol.CAP_CAN_WATCH) != 0;
            int count = (canSupply ? 1 : 0) + (canWatch ? 1 : 0);
            int subW = count == 0 ? 0 : Math.max(38, Math.min(76, (remainingW - gap * (count - 1)) / count));
            if (canSupply) {
                addRenderableWidget(Button.builder(Component.translatable("gui.magicnpcs.action.give_wraps"),
                        b -> sendAction(TomeProtocol.Action.PREVIEW, "supply:wrap", hasShiftDown() ? 0 : 1, 0))
                        .bounds(bx, footerY, subW, btnH).build());
                bx += subW + gap;
            }
            if (canWatch) {
                addRenderableWidget(Button.builder(Component.translatable("gui.magicnpcs.action.watch"),
                        b -> sendAction(TomeProtocol.Action.WATCH, "", 0, 0))
                        .bounds(bx, footerY, subW, btnH).build());
            }
        }

        addPaginationButtons(footerY, btnH);
        addListRowWidgets(panelTop + (compactLayout ? 28 : 34), footerY - 4 - bottomStatusReserve());
    }

    private void initConfirm() {
        int btnH = compactLayout ? 17 : 20;
        int footerY = panelTop + panelH - (compactLayout ? 24 : 28);
        int btnW = Math.max(54, Math.min(80, (panelW - 28) / 2));
        TomeProtocol.PreviewDto p = dto.preview();
        // §10 R15: default focus is informational / Back, never destructive!
        Button backBtn = Button.builder(Component.translatable("gui.magicnpcs.action.back"),
                b -> sendAction(actorUuid == null ? TomeProtocol.Action.PAGE : TomeProtocol.Action.INSPECT,
                        actorUuid == null ? "field_notes" : "", 0, 0))
                .bounds(panelLeft + 12, footerY, btnW, btnH).build();
        addRenderableWidget(backBtn);
        setInitialFocus(backBtn);

        if (p != null) {
            addRenderableWidget(Button.builder(Component.translatable("gui.magicnpcs.action.confirm"),
                    b -> sendAction(p.confirmAction(), p.targetActionId(), p.count(), 0))
                    .bounds(panelLeft + panelW - 12 - btnW, footerY, btnW, btnH).build());
        }
    }

    private void addListRowWidgets(int topY, int bottomY) {
        List<TomeProtocol.RowDto> rows = dto.rows();
        int rowHeight = compactLayout ? 18 : 22;
        int btnH = compactLayout ? 17 : 20;
        this.listTopY = topY;
        this.listBottomY = Math.max(topY + rowHeight, bottomY);
        int visibleSlots = Math.max(1, (this.listBottomY - topY) / rowHeight);
        this.lastVisibleSlots = visibleSlots;
        rowScrollOffset = Math.max(0, Math.min(rowScrollOffset, Math.max(0, rows.size() - visibleSlots)));

        int y = topY;
        int iconColW = 18;
        int scrollColW = rows.size() > visibleSlots ? 8 : 0;
        int rowW = Math.max(60, panelW - 24 - iconColW - scrollColW);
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
            }).bounds(panelLeft + 12 + iconColW, y, rowW, btnH).build();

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

    private void addPaginationButtons(int footerY, int btnH) {
        if (dto.totalPages() <= 1) {
            return;
        }
        int right = panelLeft + panelW - 10;
        Button nextBtn = Button.builder(Component.literal(">"),
                b -> sendAction(TomeProtocol.Action.PAGE, pageName(dto.page()), 0,
                        Math.min(dto.totalPages() - 1, dto.pageIndex() + 1)))
                .bounds(right - 22, footerY, 22, btnH).build();
        nextBtn.active = dto.pageIndex() + 1 < dto.totalPages();
        addRenderableWidget(nextBtn);

        Button prevBtn = Button.builder(Component.literal("<"),
                b -> sendAction(TomeProtocol.Action.PAGE, pageName(dto.page()), 0,
                        Math.max(0, dto.pageIndex() - 1)))
                .bounds(right - 48, footerY, 22, btnH).build();
        prevBtn.active = dto.pageIndex() > 0;
        addRenderableWidget(prevBtn);
    }

    @Override
    public void renderBackground(GuiGraphics gg, int mouseX, int mouseY, float partialTick) {
        super.renderBackground(gg, mouseX, mouseY, partialTick);
        boolean highContrast = MagicNpcsConfig.clientHighContrast();
        if (highContrast) {
            gg.fill(panelLeft, panelTop, panelLeft + panelW, panelTop + panelH, 0xFF101014);
            gg.renderOutline(panelLeft, panelTop, panelW, panelH, 0xFFFFFFFF);
        } else {
            drawNineSlicePanel(gg, panelLeft, panelTop, panelW, panelH);
        }
    }

    @Override
    public void render(GuiGraphics gg, int mouseX, int mouseY, float partialTick) {
        super.render(gg, mouseX, mouseY, partialTick);
        boolean highContrast = MagicNpcsConfig.clientHighContrast();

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
            int statusY = panelTop + panelH - (compactLayout ? 35 : 39);
            if (!bannerMessage.getString().isEmpty()) {
                gg.drawString(this.font, bannerMessage, panelLeft + 12, statusY, accentInk, false);
                statusY -= 11;
            }
            renderProgressBar(gg, statusY, accentInk);
            renderScrollbar(gg, mutedInk, accentInk);
        }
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
            int iconY = btn.getY() + Math.max(0, (btn.getHeight() - 16) / 2);
            gg.blit(tex, panelLeft + 12, iconY, 0, 0, 16, 16, 16, 16);
        }
    }

    private void renderScrollbar(GuiGraphics gg, int trackColor, int thumbColor) {
        if (dto == null || dto.rows().size() <= lastVisibleSlots || listBottomY <= listTopY) {
            return;
        }
        int total = dto.rows().size();
        int trackH = Math.max(16, listBottomY - listTopY - 2);
        int trackX = panelLeft + panelW - 14;
        gg.fill(trackX, listTopY, trackX + 3, listTopY + trackH, (trackColor & 0x00FFFFFF) | 0x55000000);
        int thumbH = Math.max(10, (trackH * lastVisibleSlots) / total);
        int maxOffset = Math.max(1, total - lastVisibleSlots);
        int thumbY = listTopY + ((trackH - thumbH) * Math.min(rowScrollOffset, maxOffset)) / maxOffset;
        gg.fill(trackX, thumbY, trackX + 3, thumbY + thumbH, thumbColor);
    }

    private void renderHeader(GuiGraphics gg, int ink, int mutedInk, int accentInk) {
        Component title = dto.page() == TomeProtocol.Page.FIELD_NOTES
                ? Component.translatable("gui.magicnpcs.field_notes")
                : prettyKeyOrLiteral(dto.subjectName());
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

    private void renderProgressBar(GuiGraphics gg, int drawY, int accentInk) {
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
        gg.drawString(this.font, text, panelLeft + 12, drawY, accentInk, false);
    }

    private boolean hasActiveProgress() {
        if (progressEndTick <= 0L) {
            return false;
        }
        long elapsed = Math.max(0L, currentClientTick() - syncedClientTick);
        return progressEndTick > (lastServerGameTime + elapsed);
    }

    private int bottomStatusReserve() {
        boolean hasBanner = !bannerMessage.getString().isEmpty();
        boolean hasProgress = hasActiveProgress();
        return (hasBanner ? 12 : 0) + (hasProgress ? 12 : 0);
    }

    private boolean scrollRowsBy(int deltaRows) {
        if (dto == null || deltaRows == 0 || dto.rows().size() <= lastVisibleSlots) {
            return false;
        }
        int maxOffset = Math.max(0, dto.rows().size() - lastVisibleSlots);
        int nextOffset = Math.max(0, Math.min(maxOffset, rowScrollOffset + deltaRows));
        if (nextOffset == rowScrollOffset) {
            return false;
        }
        rowScrollOffset = nextOffset;
        if (this.minecraft != null) {
            rebuildWidgets();
        }
        return true;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        int step = scrollY > 0.0D ? -1 : (scrollY < 0.0D ? 1 : 0);
        if (scrollRowsBy(step)) {
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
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
        if (dto != null && !dto.rows().isEmpty() && !rowButtons.isEmpty()
                && (keyCode == GLFW.GLFW_KEY_DOWN || keyCode == GLFW.GLFW_KEY_UP)) {
            int dir = keyCode == GLFW.GLFW_KEY_DOWN ? 1 : -1;
            int base = selectedRowIndex < 0 ? rowScrollOffset : selectedRowIndex;
            selectedRowIndex = Math.max(0, Math.min(dto.rows().size() - 1, base + dir));
            if (selectedRowIndex < rowScrollOffset) {
                rowScrollOffset = selectedRowIndex;
                if (this.minecraft != null) {
                    rebuildWidgets();
                }
            } else if (selectedRowIndex >= rowScrollOffset + lastVisibleSlots) {
                rowScrollOffset = Math.max(0, selectedRowIndex - lastVisibleSlots + 1);
                if (this.minecraft != null) {
                    rebuildWidgets();
                }
            }
            int visibleIdx = selectedRowIndex - rowScrollOffset;
            if (visibleIdx >= 0 && visibleIdx < rowButtons.size()) {
                setFocused(rowButtons.get(visibleIdx));
            }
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
