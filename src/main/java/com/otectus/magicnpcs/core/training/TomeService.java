package com.otectus.magicnpcs.core.training;

import com.otectus.magicnpcs.api.event.MagicNpcSchoolChangedEvent;
import com.otectus.magicnpcs.compat.BridgeStatus;
import com.otectus.magicnpcs.compat.IronsCompat;
import com.otectus.magicnpcs.config.MagicNpcsConfig;
import com.otectus.magicnpcs.core.SchoolData;
import com.otectus.magicnpcs.core.adapter.NpcAdapter;
import com.otectus.magicnpcs.core.adapter.NpcAdapters;
import com.otectus.magicnpcs.core.assignment.ActorPolicy;
import com.otectus.magicnpcs.core.assignment.HostPolicyHooks;
import com.otectus.magicnpcs.core.caster.ManagedCasterState;
import com.otectus.magicnpcs.core.caster.ReconcileReason;
import com.otectus.magicnpcs.core.loadout.LoadoutManager;
import com.otectus.magicnpcs.core.loadout.LoadoutResolution;
import com.otectus.magicnpcs.core.persistence.FieldRecords;
import com.otectus.magicnpcs.core.runtime.ServerContext;
import com.otectus.magicnpcs.network.OpenTomePacket;
import com.otectus.magicnpcs.network.TomeActionPacket;
import com.otectus.magicnpcs.network.TomeChannel;
import com.otectus.magicnpcs.network.TomeProtocol;
import com.otectus.magicnpcs.network.TomeResultPacket;
import com.otectus.magicnpcs.registry.MagicNpcsItems;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.neoforged.bus.api.ICancellableEvent;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Neutral server-authoritative School Tome service registered ONCE on the Forge bus (§5 R06).
 *
 * <p>Handles:
 * <ul>
 *   <li>Coalesced {@code EntityInteract} + {@code EntityInteractSpecific} interception for main-hand
 *       School Tome clicks (preventing villager trades, MCA dialogue/gifts, and recruit follow toggles);</li>
 *   <li>Per-player open Tome contexts ({@code 600}-tick TTL, single-use server-stored previews,
 *       throttling 8 reads / 2 mutations per 20 ticks, revision &amp; catalog epoch checks);</li>
 *   <li>All 14 {@link TomeProtocol.Action} requests + {@code TeacherHint} (1 per 20 ticks);</li>
 *   <li>Exact §5 displayed-reason precedence chain and localized villager speech/third-person text.</li>
 * </ul>
 */
public final class TomeService {

    public static final long CONTEXT_TTL_TICKS = 600L;
    private static final int MAX_READS_PER_20T = 8;
    private static final int MAX_MUTATIONS_PER_20T = 2;
    private static final long TEACHER_HINT_INTERVAL = 20L;
    private static final int ROWS_PER_PAGE = 5;

    private record DedupKey(UUID playerUuid, InteractionHand hand, UUID entityUuid, long gameTick) {}

    private record PendingPreview(
            TomeProtocol.Action confirmAction,
            String targetActionId,
            int count,
            long expectedActorRevision,
            int expectedCatalogEpoch,
            int expectedLearnDuration,
            UUID expectedSettlementId,
            TomeProtocol.PreviewDto dto
    ) {}

    private static final class TomeContext {
        final UUID token = UUID.randomUUID();
        final UUID playerUuid;
        final UUID actorUuid; // null for Field Notes
        final ResourceKey<Level> dimension;
        final int heldSlot;
        TomeProtocol.Page page;
        int pageIndex;
        long expiresAtTick;
        int lastSequence;
        PendingPreview preview;
        long readWindowStart;
        int readCount;
        long mutWindowStart;
        int mutCount;

        TomeContext(UUID playerUuid, UUID actorUuid, ResourceKey<Level> dimension, int heldSlot,
                    TomeProtocol.Page page, long expiresAtTick) {
            this.playerUuid = playerUuid;
            this.actorUuid = actorUuid;
            this.dimension = dimension;
            this.heldSlot = heldSlot;
            this.page = page;
            this.expiresAtTick = expiresAtTick;
        }
    }

    private static final Map<UUID, TomeContext> SESSIONS = new HashMap<>();
    private static final Map<UUID, Integer> LAST_FIELD_NOTES_PAGE = new HashMap<>();
    private static final Map<UUID, Long> LAST_TEACHER_HINT_TICK = new HashMap<>();
    private static final Map<DedupKey, InteractionResult> INTERACT_DEDUP = new HashMap<>();

    private TomeService() {}

    public static void clearAll() {
        SESSIONS.clear();
        LAST_FIELD_NOTES_PAGE.clear();
        LAST_TEACHER_HINT_TICK.clear();
        INTERACT_DEDUP.clear();
    }

    public static int openSessionCount() {
        return SESSIONS.size();
    }

    // --- Forge EntityInteract + EntityInteractSpecific entry point (§5 R06) ----------------------

    @SubscribeEvent
    public static void onEntityInteractSpecific(PlayerInteractEvent.EntityInteractSpecific event) {
        handleEntityClick(event, event, event.getTarget(), event::setCancellationResult);
    }

    @SubscribeEvent
    public static void onEntityInteract(PlayerInteractEvent.EntityInteract event) {
        handleEntityClick(event, event, event.getTarget(), event::setCancellationResult);
    }

    private static void handleEntityClick(PlayerInteractEvent event, ICancellableEvent cancellable,
                                          Entity target, java.util.function.Consumer<InteractionResult> setResult) {
        if (cancellable.isCanceled()) {
            return; // Respect prior cancellation (§5 R06).
        }
        Player player = event.getEntity();
        if (event.getHand() != InteractionHand.MAIN_HAND
                || !event.getItemStack().is(MagicNpcsItems.SCHOOL_TOME.get())
                || !MagicNpcsConfig.SCHOOLS_ITEM_ENABLED.get()) {
            return; // Offhand Tome, empty hand, unrelated items, disabled Tome pass through.
        }
        if (!(target instanceof Mob mob)) {
            return;
        }

        // Coalesce EntityInteractSpecific + EntityInteract in the same tick by (player, hand, entity, tick).
        long tick = player.level().getGameTime();
        DedupKey key = new DedupKey(player.getUUID(), event.getHand(), mob.getUUID(), tick);
        if (INTERACT_DEDUP.size() > 256) {
            INTERACT_DEDUP.entrySet().removeIf(e -> Math.abs(tick - e.getKey().gameTick()) > 2L);
        }
        InteractionResult prior = INTERACT_DEDUP.get(key);
        if (prior != null) {
            cancellable.setCanceled(true);
            setResult.accept(prior);
            return;
        }

        // Only intercept eligible Mobs or verified inspectable refusals (§5 R06).
        if (!shouldInterceptMob(mob)) {
            return;
        }

        cancellable.setCanceled(true);
        setResult.accept(InteractionResult.SUCCESS);
        INTERACT_DEDUP.put(key, InteractionResult.SUCCESS);

        if (!player.level().isClientSide() && player instanceof ServerPlayer sp) {
            if (sp.isShiftKeyDown()) {
                openTeachDirect(sp, mob);
            } else {
                openInspect(sp, mob);
            }
        }
    }

    /**
     * Decide whether main-hand Tome clicks should intercept {@code mob} (§5 R06):
     * - Intercepts ordinary eligible mobs (adult villagers, recruits, MCA residents, casters, etc.);
     * - Intercepts inspectable refusals (children, disabled MCA with verified real identity, authored NPCs);
     * - Passes through when MCA is disabled AND identity cannot be positively verified.
     */
    private static boolean shouldInterceptMob(Mob mob) {
        ActorPolicy.SubjectClass cls = ActorPolicy.classify(mob);
        if (cls == ActorPolicy.SubjectClass.MCA_RESIDENT) {
            // Read-only refusal for disabled MCA requires positive real identity (§5 R06).
            HostPolicyHooks.McaHook mca = HostPolicyHooks.mca().orElse(null);
            if (mca == null || mca.isQuarantined()) {
                return false; // Identity unavailable -> pass through!
            }
            return mca.isMcaEntity(mob);
        }
        return true;
    }

    // --- Lifecycle invalidation listeners --------------------------------------------------------

    @SubscribeEvent
    public static void onPlayerLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        UUID id = event.getEntity().getUUID();
        closeContext(id, null);
        ObservationService.cancelWatch(id);
        LAST_FIELD_NOTES_PAGE.remove(id);
        LAST_TEACHER_HINT_TICK.remove(id);
    }

    @SubscribeEvent
    public static void onPlayerDimChange(PlayerEvent.PlayerChangedDimensionEvent event) {
        UUID id = event.getEntity().getUUID();
        closeContext(id, "message.magicnpcs.moved");
        ObservationService.cancelWatch(id);
    }

    @SubscribeEvent
    public static void onPlayerDeath(LivingDeathEvent event) {
        if (event.getEntity() instanceof ServerPlayer sp) {
            closeContext(sp.getUUID(), "message.magicnpcs.unavailable");
            ObservationService.cancelWatch(sp.getUUID());
        }
    }

    @SubscribeEvent
    public static void onPlayerLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer sp) {
            TomeChannel.syncFeaturesTo(sp);
        }
    }

    /** Periodic validation: expire timed-out or broken contexts (slot swap, lost Tome, moved away). */
    public static void tick(ServerContext ctx) {
        if (ctx == null || SESSIONS.isEmpty()) {
            return;
        }
        long now = ctx.overworldGameTime();
        List<UUID> toClose = new ArrayList<>();
        for (TomeContext tc : SESSIONS.values()) {
            ServerPlayer sp = ctx.server().getPlayerList().getPlayer(tc.playerUuid);
            if (sp == null || !sp.isAlive() || sp.isSpectator()
                    || !sp.level().dimension().equals(tc.dimension)
                    || sp.getInventory().selected != tc.heldSlot
                    || !sp.getItemInHand(InteractionHand.MAIN_HAND).is(MagicNpcsItems.SCHOOL_TOME.get())
                    || now >= tc.expiresAtTick) {
                toClose.add(tc.playerUuid);
            }
        }
        for (UUID id : toClose) {
            closeContext(id, "message.magicnpcs.stale");
        }
    }

    public static void invalidateAllContextsOnReload() {
        for (UUID id : List.copyOf(SESSIONS.keySet())) {
            closeContext(id, "message.magicnpcs.stale");
        }
    }

    private static void closeContext(UUID playerUuid, String cancelKey) {
        TomeContext removed = SESSIONS.remove(playerUuid);
        if (InstructionService.hasActiveCourse(playerUuid)) {
            InstructionService.cancelCourse(playerUuid, cancelKey == null ? "message.magicnpcs.stale" : cancelKey);
        }
        if (removed != null && cancelKey != null) {
            ServerContext ctx = ServerContext.current();
            if (ctx != null) {
                ServerPlayer sp = ctx.server().getPlayerList().getPlayer(playerUuid);
                if (sp != null) {
                    TomeChannel.sendToPlayer(sp, new TomeResultPacket(
                            removed.token, removed.lastSequence, TrainingCatalog.current().epoch(), 0L,
                            ctx.overworldGameTime(), TomeProtocol.ResultCode.CLOSE_NOW,
                            cancelKey, List.of(), true, null, 0L));
                }
            }
        }
    }

    // --- Open entrypoints ------------------------------------------------------------------------

    /** Air use: open Field notes at player's last session page (§5 R06). */
    public static void openFieldNotes(ServerPlayer player, InteractionHand hand) {
        if (player == null || hand != InteractionHand.MAIN_HAND || !(player.level() instanceof ServerLevel sl)
                || ActorPolicy.isFakePlayer(player) || player.isSpectator()) {
            return;
        }
        long now = gameTime(sl);
        InstructionService.cancelCourse(player.getUUID(), "message.magicnpcs.stale");
        TomeContext tc = new TomeContext(player.getUUID(), null, sl.dimension(),
                player.getInventory().selected, TomeProtocol.Page.FIELD_NOTES, now + CONTEXT_TTL_TICKS);
        tc.pageIndex = LAST_FIELD_NOTES_PAGE.getOrDefault(player.getUUID(), 0);
        SESSIONS.put(player.getUUID(), tc);

        TomeProtocol.TomeDto dto = buildFieldNotesDto(player, sl, tc.pageIndex);
        TomeChannel.sendToPlayer(player, new OpenTomePacket(
                tc.token, null, TrainingCatalog.current().epoch(), 0L, tc.expiresAtTick, now, dto));
    }

    /** Right-click NPC: open Inspect (§5 R06). */
    public static void openInspect(ServerPlayer player, Mob mob) {
        openActorPage(player, mob, TomeProtocol.Page.INSPECT);
    }

    /** Sneak + right-click NPC: open Teach/Schools directly with next school highlighted — NO WRITES (§5 R06)! */
    public static void openTeachDirect(ServerPlayer player, Mob mob) {
        TomeProtocol.Page startPage = (IronsCompat.isLoaded() && MagicNpcsConfig.spellcastingEnabled()
                && MagicNpcsConfig.SCHOOLS_ENABLED.get())
                ? TomeProtocol.Page.SCHOOLS : TomeProtocol.Page.LESSONS;
        openActorPage(player, mob, startPage);
    }

    private static void openActorPage(ServerPlayer player, Mob mob, TomeProtocol.Page page) {
        if (player == null || mob == null || !(player.level() instanceof ServerLevel sl)
                || mob.level() != sl || ActorPolicy.isFakePlayer(player) || player.isSpectator()) {
            return;
        }
        long now = gameTime(sl);
        InstructionService.cancelCourse(player.getUUID(), "message.magicnpcs.stale");
        TomeContext tc = new TomeContext(player.getUUID(), mob.getUUID(), sl.dimension(),
                player.getInventory().selected, page, now + CONTEXT_TTL_TICKS);
        SESSIONS.put(player.getUUID(), tc);

        long actorRev = currentActorRevision(sl, mob);
        TomeProtocol.TomeDto dto = buildActorDto(player, sl, mob, tc);
        TomeChannel.sendToPlayer(player, new OpenTomePacket(
                tc.token, mob.getUUID(), TrainingCatalog.current().epoch(), actorRev, tc.expiresAtTick, now, dto));
    }

    // --- C2S TomeAction handler (§13 R06/R08) ----------------------------------------------------

    public static void handleActionPacket(ServerPlayer player, TomeActionPacket pkt) {
        if (player == null || pkt == null || !(player.level() instanceof ServerLevel sl)) {
            return;
        }
        long now = gameTime(sl);
        TomeContext tc = SESSIONS.get(player.getUUID());
        // Always honor CLOSE unconditionally (§13).
        if (pkt.action() == TomeProtocol.Action.CLOSE) {
            if (tc != null && tc.token.equals(pkt.token())) {
                closeContext(player.getUUID(), null);
            }
            return;
        }
        if (tc == null || !tc.token.equals(pkt.token()) || now >= tc.expiresAtTick) {
            sendClose(player, pkt.token(), pkt.sequence(), now, "message.magicnpcs.stale");
            return;
        }
        if (pkt.sequence() <= tc.lastSequence) {
            return; // Ignore duplicate/out-of-order sequence
        }
        tc.lastSequence = pkt.sequence();
        tc.expiresAtTick = now + CONTEXT_TTL_TICKS;

        // Validate held Tome & slot & player state.
        if (!player.isAlive() || player.isSpectator() || ActorPolicy.isFakePlayer(player)
                || !player.level().dimension().equals(tc.dimension)
                || player.getInventory().selected != tc.heldSlot
                || !player.getItemInHand(InteractionHand.MAIN_HAND).is(MagicNpcsItems.SCHOOL_TOME.get())) {
            closeContext(player.getUUID(), "message.magicnpcs.stale");
            return;
        }

        // Throttle reads (8 / 20t) and mutations (2 / 20t) (§13).
        boolean isMutation = isMutationAction(pkt.action());
        if (!checkThrottle(tc, isMutation, now)) {
            sendResult(player, tc, pkt.sequence(), 0L, now, TomeProtocol.ResultCode.THROTTLED,
                    "message.magicnpcs.throttled", List.of(), false, null, 0L);
            return;
        }

        // Check catalog epoch match.
        int currentEpoch = TrainingCatalog.current().epoch();
        if (pkt.expectedEpoch() != currentEpoch) {
            refreshContext(player, sl, tc, pkt.sequence(), now, TomeProtocol.ResultCode.STALE,
                    "message.magicnpcs.stale", List.of());
            return;
        }

        // Handle player-only Field Notes actions (no actor required).
        if (pkt.action() == TomeProtocol.Action.OPT_IN) {
            handleOptIn(player, sl, tc, pkt, now);
            return;
        }
        if (tc.actorUuid == null) {
            handleFieldNotesAction(player, sl, tc, pkt, now);
            return;
        }

        // Resolve live actor from server-held token (never trust client UUID/pos!).
        Entity ent = sl.getEntity(tc.actorUuid);
        if (!(ent instanceof Mob mob) || !mob.isAlive() || mob.isRemoved() || mob.level() != sl) {
            closeContext(player.getUUID(), "message.magicnpcs.unavailable");
            return;
        }
        long liveRev = currentActorRevision(sl, mob);
        if (isMutation && pkt.expectedRevision() != liveRev) {
            tc.preview = null;
            refreshContext(player, sl, tc, pkt.sequence(), now, TomeProtocol.ResultCode.STALE,
                    "message.magicnpcs.stale", List.of());
            return;
        }

        switch (pkt.action()) {
            case INSPECT -> {
                tc.page = TomeProtocol.Page.INSPECT;
                tc.pageIndex = 0;
                tc.preview = null;
                refreshContext(player, sl, tc, pkt.sequence(), now, TomeProtocol.ResultCode.OK, "", List.of());
            }
            case PAGE -> {
                // targetId optionally names target Page ("inspect", "schools", "lessons", "field_notes")
                TomeProtocol.Page targetPage = parsePage(pkt.targetId(), tc.page);
                tc.page = targetPage;
                tc.pageIndex = pkt.pageIndex();
                tc.preview = null;
                refreshContext(player, sl, tc, pkt.sequence(), now, TomeProtocol.ResultCode.OK, "", List.of());
            }
            case PREVIEW -> handleActorPreview(player, sl, mob, tc, pkt, liveRev, now);
            case WATCH -> handleWatch(player, sl, mob, tc, pkt, now);
            case LEARN -> handleLearnConfirm(player, sl, mob, tc, pkt, now);
            case TEACH -> handleTeachConfirm(player, sl, mob, tc, pkt, liveRev, now);
            case SUPPLY -> handleSupplyConfirm(player, sl, mob, tc, pkt, now);
            case REMOVE -> handleRemoveLessonConfirm(player, sl, mob, tc, pkt, now);
            case SET -> handleSetSchoolConfirm(player, sl, mob, tc, pkt, now);
            case STOP -> handleStopCastingConfirm(player, sl, mob, tc, pkt, now);
            case AUTO -> handleReturnToAutoConfirm(player, sl, mob, tc, pkt, now);
            default -> sendResult(player, tc, pkt.sequence(), liveRev, now, TomeProtocol.ResultCode.DENIED,
                    "message.magicnpcs.stale", List.of(), false, null, 0L);
        }
    }

    private static void handleOptIn(ServerPlayer player, ServerLevel sl, TomeContext tc,
                                    TomeActionPacket pkt, long now) {
        FieldRecords records = FieldRecords.get(sl);
        if (records == null || records.isReadOnly()) {
            sendResult(player, tc, pkt.sequence(), 0L, now, TomeProtocol.ResultCode.DENIED,
                    "message.magicnpcs.unavailable", List.of(), false, null, 0L);
            return;
        }
        FieldRecords.PlayerRecord pr = records.getOrCreatePlayer(player.getUUID());
        boolean next = !pr.acceptHelp();
        pr.setAcceptHelp(next);
        records.markModified();
        refreshContext(player, sl, tc, pkt.sequence(), now, TomeProtocol.ResultCode.COMPLETED,
                next ? "message.magicnpcs.opt_in.on" : "message.magicnpcs.opt_in.off", List.of());
    }

    private static void handleFieldNotesAction(ServerPlayer player, ServerLevel sl, TomeContext tc,
                                               TomeActionPacket pkt, long now) {
        switch (pkt.action()) {
            case PAGE -> {
                tc.page = TomeProtocol.Page.FIELD_NOTES;
                tc.pageIndex = pkt.pageIndex();
                tc.preview = null;
                LAST_FIELD_NOTES_PAGE.put(player.getUUID(), tc.pageIndex);
                refreshContext(player, sl, tc, pkt.sequence(), now, TomeProtocol.ResultCode.OK, "", List.of());
            }
            case INSPECT -> {
                tc.page = TomeProtocol.Page.FIELD_NOTES;
                tc.preview = null;
                String msgKey = "";
                if (pkt.targetId() != null && !pkt.targetId().isEmpty()) {
                    LessonDefinition inspected = TrainingCatalog.current()
                            .lesson(ResourceLocation.tryParse(pkt.targetId()));
                    if (inspected != null) {
                        msgKey = inspected.descriptionKey();
                    }
                }
                refreshContext(player, sl, tc, pkt.sequence(), now, TomeProtocol.ResultCode.OK, msgKey, List.of());
            }
            case PREVIEW -> {
                ResourceLocation lid = ResourceLocation.tryParse(pkt.targetId());
                LessonDefinition def = TrainingCatalog.current().lesson(lid);
                if (def == null || !def.isMagical() || !MagicNpcsConfig.fieldEnabled()
                        || !MagicNpcsConfig.fieldMagicalLessons() || !MagicNpcsConfig.fieldIndependentStudy()
                        || !IronsCompat.isLoaded()) {
                    sendResult(player, tc, pkt.sequence(), 0L, now, TomeProtocol.ResultCode.DENIED,
                            "message.magicnpcs.no_iron", List.of(), false, null, 0L);
                    return;
                }
                FieldRecords records = FieldRecords.get(sl);
                FieldRecords.PlayerRecord pr = records == null ? null : records.peekPlayer(player.getUUID());
                if (pr != null && pr.knows(def.id())) {
                    sendResult(player, tc, pkt.sequence(), 0L, now, TomeProtocol.ResultCode.DENIED,
                            "message.magicnpcs.already_known", List.of(), false, null, 0L);
                    return;
                }
                BlockPos station = InstructionService.findStudyStation(player);
                if (station == null) {
                    sendResult(player, tc, pkt.sequence(), 0L, now, TomeProtocol.ResultCode.DENIED,
                            "message.magicnpcs.short.study", List.of(), false, null, 0L);
                    return;
                }
                if (!player.isCreative()
                        && (!InstructionService.hasItems(player.getInventory(), Items.BOOK, 1)
                        || !InstructionService.hasItems(player.getInventory(), Items.LAPIS_LAZULI, 1))) {
                    sendResult(player, tc, pkt.sequence(), 0L, now, TomeProtocol.ResultCode.DENIED,
                            "message.magicnpcs.short.study", List.of(), false, null, 0L);
                    return;
                }
                TomeProtocol.PreviewDto prev = new TomeProtocol.PreviewDto(
                        TomeProtocol.Action.STUDY, def.id().toString(), 1,
                        def.titleKey(), "gui.magicnpcs.preview.unknown", def.titleKey(),
                        player.isCreative() ? "gui.magicnpcs.cost.free" : "gui.magicnpcs.cost.study",
                        "", MagicNpcsConfig.fieldStudyTicks());
                tc.preview = new PendingPreview(TomeProtocol.Action.STUDY, def.id().toString(), 1,
                        0L, TrainingCatalog.current().epoch(), MagicNpcsConfig.fieldStudyTicks(), null, prev);
                tc.page = TomeProtocol.Page.CONFIRM;
                refreshContext(player, sl, tc, pkt.sequence(), now, TomeProtocol.ResultCode.PREVIEW_READY, "", List.of());
            }
            case STUDY -> {
                PendingPreview p = tc.preview;
                if (p == null || p.confirmAction() != TomeProtocol.Action.STUDY
                        || !p.targetActionId().equals(pkt.targetId())) {
                    sendResult(player, tc, pkt.sequence(), 0L, now, TomeProtocol.ResultCode.STALE,
                            "message.magicnpcs.stale", List.of(), false, null, 0L);
                    return;
                }
                tc.preview = null;
                LessonDefinition def = TrainingCatalog.current().lesson(ResourceLocation.tryParse(p.targetActionId()));
                BlockPos station = InstructionService.findStudyStation(player);
                if (def == null || station == null) {
                    refreshContext(player, sl, tc, pkt.sequence(), now, TomeProtocol.ResultCode.DENIED,
                            "message.magicnpcs.short.study", List.of());
                    return;
                }
                if (!player.isCreative()
                        && (!InstructionService.hasItems(player.getInventory(), Items.BOOK, 1)
                        || !InstructionService.hasItems(player.getInventory(), Items.LAPIS_LAZULI, 1))) {
                    refreshContext(player, sl, tc, pkt.sequence(), now, TomeProtocol.ResultCode.DENIED,
                            "message.magicnpcs.short.study", List.of());
                    return;
                }
                long endTick = InstructionService.startStudy(player, station, def,
                        TrainingCatalog.current().epoch(), courseCallback(tc.token));
                if (endTick < 0L) {
                    refreshContext(player, sl, tc, pkt.sequence(), now, TomeProtocol.ResultCode.DENIED,
                            "message.magicnpcs.teacher.busy", List.of());
                    return;
                }
                tc.page = TomeProtocol.Page.FIELD_NOTES;
                String studySecs = String.valueOf(Math.max(1L, (endTick - now + 19L) / 20L));
                sendResult(player, tc, pkt.sequence(), 0L, now, TomeProtocol.ResultCode.STARTED_PROGRESS,
                        "gui.magicnpcs.progress.studying", List.of(studySecs), false,
                        buildFieldNotesDto(player, sl, tc.pageIndex), endTick);
            }
            default -> sendResult(player, tc, pkt.sequence(), 0L, now, TomeProtocol.ResultCode.DENIED,
                    "message.magicnpcs.stale", List.of(), false, null, 0L);
        }
    }

    // --- Actor Previews (§5 R06: single-use server-stored preview before Confirm) ----------------

    private static void handleActorPreview(ServerPlayer player, ServerLevel sl, Mob mob,
                                           TomeContext tc, TomeActionPacket pkt, long liveRev, long now) {
        // Target syntax: "<subaction>:<id>" e.g. "set:irons_spellbooks:fire", "learn:magicnpcs:second_wind",
        // "teach:magicnpcs:dress_wounds", "supply:wrap", "remove:lesson", "stop:cast", "auto:default".
        String raw = pkt.targetId();
        int sep = raw.indexOf(':');
        String verb = sep > 0 ? raw.substring(0, sep) : raw;
        String arg = sep > 0 ? raw.substring(sep + 1) : "";

        switch (verb) {
            case "set" -> previewSetSchool(player, sl, mob, tc, pkt, arg, liveRev, now);
            case "stop" -> previewStopCasting(player, sl, mob, tc, pkt, liveRev, now);
            case "auto" -> previewReturnToAuto(player, sl, mob, tc, pkt, liveRev, now);
            case "learn" -> previewLearn(player, sl, mob, tc, pkt, arg, liveRev, now);
            case "teach" -> previewTeach(player, sl, mob, tc, pkt, arg, liveRev, now);
            case "remove" -> previewRemoveLesson(player, sl, mob, tc, pkt, liveRev, now);
            case "supply" -> previewSupply(player, sl, mob, tc, pkt, pkt.count(), liveRev, now);
            default -> sendResult(player, tc, pkt.sequence(), liveRev, now, TomeProtocol.ResultCode.DENIED,
                    "message.magicnpcs.stale", List.of(), false, null, 0L);
        }
    }

    private static void previewSetSchool(ServerPlayer player, ServerLevel sl, Mob mob, TomeContext tc,
                                         TomeActionPacket pkt, String schoolRaw, long liveRev, long now) {
        ActorPolicy.AuthorityVerdict auth = ActorPolicy.authorizePlayer(
                player, mob, ActorPolicy.ActionKind.ASSIGN_SCHOOL);
        if (!auth.allowed()) {
            denyWithReason(player, sl, mob, tc, pkt, liveRev, now, auth.messageKey());
            return;
        }
        ResourceLocation schoolId = ResourceLocation.tryParse(schoolRaw);
        HostPolicyHooks.IronsHook irons = HostPolicyHooks.irons().orElse(null);
        if (schoolId == null || irons == null || !irons.isLoaded() || !irons.isSchoolUsable(mob, schoolId)) {
            denyWithReason(player, sl, mob, tc, pkt, liveRev, now, "message.magicnpcs.no_spells");
            return;
        }
        UUID settlementId = currentGuardSettlement(player, sl, mob);
        String before = describeCurrentSchoolKey(mob);
        TomeProtocol.PreviewDto prev = new TomeProtocol.PreviewDto(
                TomeProtocol.Action.SET, schoolId.toString(), 0,
                "gui.magicnpcs.confirm.set_school", before, schoolId.toString(),
                "gui.magicnpcs.cost.free", "", 0);
        tc.preview = new PendingPreview(TomeProtocol.Action.SET, schoolId.toString(), 0,
                liveRev, TrainingCatalog.current().epoch(), 0, settlementId, prev);
        tc.page = TomeProtocol.Page.CONFIRM;
        refreshContext(player, sl, tc, pkt.sequence(), now, TomeProtocol.ResultCode.PREVIEW_READY, "", List.of());
    }

    private static void previewStopCasting(ServerPlayer player, ServerLevel sl, Mob mob, TomeContext tc,
                                           TomeActionPacket pkt, long liveRev, long now) {
        ActorPolicy.AuthorityVerdict auth = ActorPolicy.authorizePlayer(
                player, mob, ActorPolicy.ActionKind.STOP_CASTING);
        if (!auth.allowed()) {
            denyWithReason(player, sl, mob, tc, pkt, liveRev, now, auth.messageKey());
            return;
        }
        UUID settlementId = currentGuardSettlement(player, sl, mob);
        TomeProtocol.PreviewDto prev = new TomeProtocol.PreviewDto(
                TomeProtocol.Action.STOP, "stop", 0,
                "gui.magicnpcs.action.stop_casting", describeCurrentSchoolKey(mob),
                "gui.magicnpcs.status.stopped", "gui.magicnpcs.cost.free",
                "message.magicnpcs.manual.stop", 0);
        tc.preview = new PendingPreview(TomeProtocol.Action.STOP, "stop", 0,
                liveRev, TrainingCatalog.current().epoch(), 0, settlementId, prev);
        tc.page = TomeProtocol.Page.CONFIRM;
        refreshContext(player, sl, tc, pkt.sequence(), now, TomeProtocol.ResultCode.PREVIEW_READY, "", List.of());
    }

    private static void previewReturnToAuto(ServerPlayer player, ServerLevel sl, Mob mob, TomeContext tc,
                                            TomeActionPacket pkt, long liveRev, long now) {
        ActorPolicy.AuthorityVerdict auth = ActorPolicy.authorizePlayer(
                player, mob, ActorPolicy.ActionKind.RETURN_TO_AUTO);
        if (!auth.allowed()) {
            denyWithReason(player, sl, mob, tc, pkt, liveRev, now, auth.messageKey());
            return;
        }
        UUID settlementId = currentGuardSettlement(player, sl, mob);
        TomeProtocol.PreviewDto prev = new TomeProtocol.PreviewDto(
                TomeProtocol.Action.AUTO, "auto", 0,
                "gui.magicnpcs.action.use_default", describeCurrentSchoolKey(mob),
                "gui.magicnpcs.source.default", "gui.magicnpcs.cost.free",
                "message.magicnpcs.manual.auto", 0);
        tc.preview = new PendingPreview(TomeProtocol.Action.AUTO, "auto", 0,
                liveRev, TrainingCatalog.current().epoch(), 0, settlementId, prev);
        tc.page = TomeProtocol.Page.CONFIRM;
        refreshContext(player, sl, tc, pkt.sequence(), now, TomeProtocol.ResultCode.PREVIEW_READY, "", List.of());
    }

    private static void previewLearn(ServerPlayer player, ServerLevel sl, Mob mob, TomeContext tc,
                                     TomeActionPacket pkt, String lessonRaw, long liveRev, long now) {
        ResourceLocation lid = ResourceLocation.tryParse(lessonRaw);
        LessonDefinition def = TrainingCatalog.current().lesson(lid);
        if (def == null || !MagicNpcsConfig.fieldEnabled()) {
            denyWithReason(player, sl, mob, tc, pkt, liveRev, now, "message.magicnpcs.stale");
            return;
        }
        if (def.isMagical() && (!IronsCompat.isLoaded() || !MagicNpcsConfig.fieldMagicalLessons())) {
            denyWithReason(player, sl, mob, tc, pkt, liveRev, now, "message.magicnpcs.no_iron");
            return;
        }
        if (!offeredTeacherSubjects(sl, mob).contains(def.id())) {
            denyWithReason(player, sl, mob, tc, pkt, liveRev, now, "message.magicnpcs.teacher.busy");
            return;
        }
        ActorPolicy.ActionKind authAct = def.isMagical()
                ? ActorPolicy.ActionKind.LEARN_MAGICAL : ActorPolicy.ActionKind.LEARN_PRACTICAL;
        ActorPolicy.AuthorityVerdict auth = ActorPolicy.authorizePlayer(player, mob, authAct);
        if (!auth.allowed()) {
            denyWithReason(player, sl, mob, tc, pkt, liveRev, now, auth.messageKey());
            return;
        }
        // Check if starting practical lesson: Review is free read-only explanation (§11).
        FieldRecords records = FieldRecords.get(sl);
        FieldRecords.PlayerRecord pr = records == null ? null : records.peekPlayer(player.getUUID());
        if (def.starting() || (pr != null && pr.knows(def.id()))) {
            sendResult(player, tc, pkt.sequence(), liveRev, now, TomeProtocol.ResultCode.OK,
                    def.descriptionKey(), List.of(), false, buildActorDto(player, sl, mob, tc), 0L);
            return;
        }
        FieldRecords.ActorRecord ar = records == null ? null : records.peekActor(mob.getUUID());
        if (ar != null && ar.teacherCooldownRemaining(now) > 0L) {
            denyWithReason(player, sl, mob, tc, pkt, liveRev, now, "message.magicnpcs.teacher.busy");
            return;
        }
        int duration = InstructionService.computeLearnDuration(mob);
        TomeProtocol.PreviewDto prev = new TomeProtocol.PreviewDto(
                TomeProtocol.Action.LEARN, def.id().toString(), 0,
                def.titleKey(), "gui.magicnpcs.preview.unknown", def.titleKey(),
                "gui.magicnpcs.cost.free", "", duration);
        tc.preview = new PendingPreview(TomeProtocol.Action.LEARN, def.id().toString(), 0,
                liveRev, TrainingCatalog.current().epoch(), duration, null, prev);
        tc.page = TomeProtocol.Page.CONFIRM;
        refreshContext(player, sl, tc, pkt.sequence(), now, TomeProtocol.ResultCode.PREVIEW_READY, "", List.of());
    }

    private static void previewTeach(ServerPlayer player, ServerLevel sl, Mob mob, TomeContext tc,
                                     TomeActionPacket pkt, String lessonRaw, long liveRev, long now) {
        ResourceLocation lid = ResourceLocation.tryParse(lessonRaw);
        LessonDefinition def = TrainingCatalog.current().lesson(lid);
        if (def == null || !MagicNpcsConfig.fieldEnabled()) {
            denyWithReason(player, sl, mob, tc, pkt, liveRev, now, "message.magicnpcs.stale");
            return;
        }
        ActorPolicy.ActionKind teachKind = def.isMagical()
                ? ActorPolicy.ActionKind.TEACH_MAGICAL : ActorPolicy.ActionKind.TEACH_PRACTICAL;
        ActorPolicy.AuthorityVerdict auth = ActorPolicy.authorizePlayer(player, mob, teachKind);
        if (!auth.allowed()) {
            denyWithReason(player, sl, mob, tc, pkt, liveRev, now, auth.messageKey());
            return;
        }
        FieldRecords records = FieldRecords.get(sl);
        FieldRecords.PlayerRecord pr = records == null ? null : records.peekPlayer(player.getUUID());
        if (!def.starting() && (pr == null || !pr.knows(def.id()))) {
            denyWithReason(player, sl, mob, tc, pkt, liveRev, now, "message.magicnpcs.lesson_unknown");
            return;
        }
        String compatError = checkLessonCompatibleWithHelper(mob, def);
        if (compatError != null) {
            denyWithReason(player, sl, mob, tc, pkt, liveRev, now, compatError);
            return;
        }
        if (!player.isCreative() && !InstructionService.hasItems(player.getInventory(), Items.PAPER, 1)) {
            denyWithReason(player, sl, mob, tc, pkt, liveRev, now, "message.magicnpcs.short.paper");
            return;
        }
        FieldRecords.ActorRecord ar = records == null ? null : records.peekActor(mob.getUUID());
        String before = (ar != null && ar.equippedLesson() != null)
                ? lessonTitleKey(ar.equippedLesson()) : "gui.magicnpcs.none";
        String warning = "";
        if (def.action().isOffensiveShot()) {
            HostPolicyHooks.IronsHook ih = HostPolicyHooks.irons().orElse(null);
            if (ih != null && ih.effectiveInstalledSpells(mob).size() <= 1) {
                warning = "gui.magicnpcs.warn.reserves_only_attack";
            }
        }
        UUID settlementId = currentGuardSettlement(player, sl, mob);
        TomeProtocol.PreviewDto prev = new TomeProtocol.PreviewDto(
                TomeProtocol.Action.TEACH, def.id().toString(), 1,
                def.titleKey(), before, def.titleKey(),
                player.isCreative() ? "gui.magicnpcs.cost.free" : "gui.magicnpcs.cost.paper",
                warning, MagicNpcsConfig.fieldTeachTicks());
        tc.preview = new PendingPreview(TomeProtocol.Action.TEACH, def.id().toString(), 1,
                liveRev, TrainingCatalog.current().epoch(), MagicNpcsConfig.fieldTeachTicks(), settlementId, prev);
        tc.page = TomeProtocol.Page.CONFIRM;
        refreshContext(player, sl, tc, pkt.sequence(), now, TomeProtocol.ResultCode.PREVIEW_READY, "", List.of());
    }

    private static void previewRemoveLesson(ServerPlayer player, ServerLevel sl, Mob mob, TomeContext tc,
                                            TomeActionPacket pkt, long liveRev, long now) {
        ActorPolicy.AuthorityVerdict auth = ActorPolicy.authorizePlayer(
                player, mob, ActorPolicy.ActionKind.REMOVE_LESSON);
        if (!auth.allowed()) {
            denyWithReason(player, sl, mob, tc, pkt, liveRev, now, auth.messageKey());
            return;
        }
        FieldRecords records = FieldRecords.get(sl);
        FieldRecords.ActorRecord ar = records == null ? null : records.peekActor(mob.getUUID());
        if (ar == null || ar.equippedLesson() == null) {
            denyWithReason(player, sl, mob, tc, pkt, liveRev, now, "message.magicnpcs.stale");
            return;
        }
        UUID settlementId = currentGuardSettlement(player, sl, mob);
        TomeProtocol.PreviewDto prev = new TomeProtocol.PreviewDto(
                TomeProtocol.Action.REMOVE, "remove", 0,
                "gui.magicnpcs.action.remove_lesson", lessonTitleKey(ar.equippedLesson()),
                "gui.magicnpcs.none", "gui.magicnpcs.cost.free", "", 0);
        tc.preview = new PendingPreview(TomeProtocol.Action.REMOVE, "remove", 0,
                liveRev, TrainingCatalog.current().epoch(), 0, settlementId, prev);
        tc.page = TomeProtocol.Page.CONFIRM;
        refreshContext(player, sl, tc, pkt.sequence(), now, TomeProtocol.ResultCode.PREVIEW_READY, "", List.of());
    }

    private static void previewSupply(ServerPlayer player, ServerLevel sl, Mob mob, TomeContext tc,
                                      TomeActionPacket pkt, int requested, long liveRev, long now) {
        ActorPolicy.AuthorityVerdict auth = ActorPolicy.authorizePlayer(
                player, mob, ActorPolicy.ActionKind.SUPPLY_WRAPS);
        if (!auth.allowed()) {
            denyWithReason(player, sl, mob, tc, pkt, liveRev, now, auth.messageKey());
            return;
        }
        FieldRecords records = FieldRecords.get(sl);
        FieldRecords.ActorRecord ar = records == null ? null : records.peekActor(mob.getUUID());
        LessonDefinition eq = (ar == null || ar.equippedLesson() == null)
                ? null : TrainingCatalog.current().lesson(ar.equippedLesson());
        if (eq == null || !eq.isPractical()) {
            denyWithReason(player, sl, mob, tc, pkt, liveRev, now, "message.magicnpcs.supply.needs_practical");
            return;
        }
        int cap = MagicNpcsConfig.fieldSupplyLimit();
        int free = Math.max(0, cap - ar.wrapUses());
        int have = player.isCreative() ? cap : InstructionService.countItems(player.getInventory(), MagicNpcsItems.FIELD_WRAP.get());
        int want = requested <= 0 ? free : requested;
        int actual = Math.min(want, Math.min(free, have));
        if (actual <= 0) {
            denyWithReason(player, sl, mob, tc, pkt, liveRev, now,
                    free <= 0 ? "message.magicnpcs.supply.full" : "message.magicnpcs.supply.none_held");
            return;
        }
        TomeProtocol.PreviewDto prev = new TomeProtocol.PreviewDto(
                TomeProtocol.Action.SUPPLY, "wrap", actual,
                "gui.magicnpcs.action.give_wraps",
                ar.wrapUses() + "/" + cap, (ar.wrapUses() + actual) + "/" + cap,
                "item.magicnpcs.field_wrap", "", 0);
        tc.preview = new PendingPreview(TomeProtocol.Action.SUPPLY, "wrap", actual,
                liveRev, TrainingCatalog.current().epoch(), 0, null, prev);
        tc.page = TomeProtocol.Page.CONFIRM;
        refreshContext(player, sl, tc, pkt.sequence(), now, TomeProtocol.ResultCode.PREVIEW_READY, "", List.of());
    }

    // --- Confirmed action commits ----------------------------------------------------------------

    private static void handleWatch(ServerPlayer player, ServerLevel sl, Mob mob, TomeContext tc,
                                    TomeActionPacket pkt, long now) {
        if (!IronsCompat.isLoaded() || !MagicNpcsConfig.fieldEnabled() || !MagicNpcsConfig.fieldMagicalLessons()) {
            denyWithReason(player, sl, mob, tc, pkt, currentActorRevision(sl, mob), now, "message.magicnpcs.no_iron");
            return;
        }
        ActorPolicy.AuthorityVerdict auth = ActorPolicy.authorizePlayer(
                player, mob, ActorPolicy.ActionKind.WATCH);
        if (!auth.allowed()) {
            denyWithReason(player, sl, mob, tc, pkt, currentActorRevision(sl, mob), now, auth.messageKey());
            return;
        }
        if (!ObservationService.startWatch(player, mob)) {
            denyWithReason(player, sl, mob, tc, pkt, currentActorRevision(sl, mob), now, "message.magicnpcs.unavailable");
            return;
        }
        refreshContext(player, sl, tc, pkt.sequence(), now, TomeProtocol.ResultCode.COMPLETED,
                "message.magicnpcs.watch.started", List.of());
    }

    private static void handleLearnConfirm(ServerPlayer player, ServerLevel sl, Mob mob, TomeContext tc,
                                           TomeActionPacket pkt, long now) {
        PendingPreview p = consumeMatchingPreview(tc, TomeProtocol.Action.LEARN, pkt.targetId());
        if (p == null) {
            refreshContext(player, sl, tc, pkt.sequence(), now, TomeProtocol.ResultCode.STALE,
                    "message.magicnpcs.stale", List.of());
            return;
        }
        LessonDefinition def = TrainingCatalog.current().lesson(ResourceLocation.tryParse(p.targetActionId()));
        if (def == null || InstructionService.computeLearnDuration(mob) != p.expectedLearnDuration()) {
            refreshContext(player, sl, tc, pkt.sequence(), now, TomeProtocol.ResultCode.STALE,
                    "message.magicnpcs.stale", List.of());
            return;
        }
        ActorPolicy.ActionKind authAct = def.isMagical()
                ? ActorPolicy.ActionKind.LEARN_MAGICAL : ActorPolicy.ActionKind.LEARN_PRACTICAL;
        ActorPolicy.AuthorityVerdict auth = ActorPolicy.authorizePlayer(player, mob, authAct);
        if (!auth.allowed()) {
            denyWithReason(player, sl, mob, tc, pkt, currentActorRevision(sl, mob), now, auth.messageKey());
            return;
        }
        long endTick = InstructionService.startLearn(player, mob, def,
                TrainingCatalog.current().epoch(), courseCallback(tc.token));
        if (endTick < 0L) {
            denyWithReason(player, sl, mob, tc, pkt, currentActorRevision(sl, mob), now, "message.magicnpcs.teacher.busy");
            return;
        }
        tc.page = TomeProtocol.Page.LESSONS;
        String learnSecs = String.valueOf(Math.max(1L, (endTick - now + 19L) / 20L));
        sendResult(player, tc, pkt.sequence(), currentActorRevision(sl, mob), now,
                TomeProtocol.ResultCode.STARTED_PROGRESS, "gui.magicnpcs.progress.learning", List.of(learnSecs),
                false, buildActorDto(player, sl, mob, tc), endTick);
    }

    private static void handleTeachConfirm(ServerPlayer player, ServerLevel sl, Mob mob, TomeContext tc,
                                           TomeActionPacket pkt, long liveRev, long now) {
        PendingPreview p = consumeMatchingPreview(tc, TomeProtocol.Action.TEACH, pkt.targetId());
        if (p == null || p.expectedActorRevision() != liveRev) {
            refreshContext(player, sl, tc, pkt.sequence(), now, TomeProtocol.ResultCode.STALE,
                    "message.magicnpcs.stale", List.of());
            return;
        }
        LessonDefinition def = TrainingCatalog.current().lesson(ResourceLocation.tryParse(p.targetActionId()));
        if (def == null || checkLessonCompatibleWithHelper(mob, def) != null) {
            refreshContext(player, sl, tc, pkt.sequence(), now, TomeProtocol.ResultCode.STALE,
                    "message.magicnpcs.stale", List.of());
            return;
        }
        ActorPolicy.ActionKind teachKind = def.isMagical()
                ? ActorPolicy.ActionKind.TEACH_MAGICAL : ActorPolicy.ActionKind.TEACH_PRACTICAL;
        ActorPolicy.AuthorityVerdict auth = ActorPolicy.authorizePlayer(player, mob, teachKind);
        if (!auth.allowed()) {
            denyWithReason(player, sl, mob, tc, pkt, liveRev, now, auth.messageKey());
            return;
        }
        long endTick = InstructionService.startTeach(player, mob, def, liveRev,
                TrainingCatalog.current().epoch(), p.expectedSettlementId(), courseCallback(tc.token));
        if (endTick < 0L) {
            denyWithReason(player, sl, mob, tc, pkt, liveRev, now, "message.magicnpcs.teacher.busy");
            return;
        }
        tc.page = TomeProtocol.Page.LESSONS;
        String teachSecs = String.valueOf(Math.max(1L, (endTick - now + 19L) / 20L));
        sendResult(player, tc, pkt.sequence(), liveRev, now, TomeProtocol.ResultCode.STARTED_PROGRESS,
                "gui.magicnpcs.progress.teaching", List.of(teachSecs), false,
                buildActorDto(player, sl, mob, tc), endTick);
    }

    private static void handleSupplyConfirm(ServerPlayer player, ServerLevel sl, Mob mob, TomeContext tc,
                                            TomeActionPacket pkt, long now) {
        PendingPreview p = consumeMatchingPreview(tc, TomeProtocol.Action.SUPPLY, pkt.targetId());
        if (p == null) {
            refreshContext(player, sl, tc, pkt.sequence(), now, TomeProtocol.ResultCode.STALE,
                    "message.magicnpcs.stale", List.of());
            return;
        }
        ActorPolicy.AuthorityVerdict auth = ActorPolicy.authorizePlayer(
                player, mob, ActorPolicy.ActionKind.SUPPLY_WRAPS);
        if (!auth.allowed()) {
            denyWithReason(player, sl, mob, tc, pkt, currentActorRevision(sl, mob), now, auth.messageKey());
            return;
        }
        FieldRecords records = FieldRecords.get(sl);
        if (records == null || records.isReadOnly()) {
            denyWithReason(player, sl, mob, tc, pkt, currentActorRevision(sl, mob), now, "message.magicnpcs.unavailable");
            return;
        }
        FieldRecords.ActorRecord ar = records.peekActor(mob.getUUID());
        LessonDefinition eq = (ar == null || ar.equippedLesson() == null)
                ? null : TrainingCatalog.current().lesson(ar.equippedLesson());
        if (eq == null || !eq.isPractical()) {
            denyWithReason(player, sl, mob, tc, pkt, currentActorRevision(sl, mob), now,
                    "message.magicnpcs.supply.needs_practical");
            return;
        }
        int cap = MagicNpcsConfig.fieldSupplyLimit();
        int free = Math.max(0, cap - ar.wrapUses());
        int have = player.isCreative() ? cap : InstructionService.countItems(player.getInventory(), MagicNpcsItems.FIELD_WRAP.get());
        int take = Math.min(p.count(), Math.min(free, have));
        if (take <= 0) {
            denyWithReason(player, sl, mob, tc, pkt, currentActorRevision(sl, mob), now,
                    free <= 0 ? "message.magicnpcs.supply.full" : "message.magicnpcs.supply.none_held");
            return;
        }
        if (!player.isCreative()) {
            InstructionService.consumeItems(player.getInventory(), MagicNpcsItems.FIELD_WRAP.get(), take);
        }
        int added = ar.addWraps(take, cap);
        records.markModified();
        FieldAdvancements.award(player, FieldAdvancements.SUPPLY);
        sl.playSound(null, mob.blockPosition(), SoundEvents.WOOL_PLACE, SoundSource.PLAYERS, 0.45F, 1.15F);

        tc.page = TomeProtocol.Page.INSPECT;
        refreshContext(player, sl, tc, pkt.sequence(), now, TomeProtocol.ResultCode.COMPLETED,
                "message.magicnpcs.supply.accepted", List.of(String.valueOf(added)));
    }

    private static void handleRemoveLessonConfirm(ServerPlayer player, ServerLevel sl, Mob mob, TomeContext tc,
                                                  TomeActionPacket pkt, long now) {
        PendingPreview p = consumeMatchingPreview(tc, TomeProtocol.Action.REMOVE, pkt.targetId());
        if (p == null) {
            refreshContext(player, sl, tc, pkt.sequence(), now, TomeProtocol.ResultCode.STALE,
                    "message.magicnpcs.stale", List.of());
            return;
        }
        ActorPolicy.AuthorityVerdict auth = ActorPolicy.authorizePlayer(
                player, mob, ActorPolicy.ActionKind.REMOVE_LESSON);
        if (!auth.allowed()) {
            denyWithReason(player, sl, mob, tc, pkt, currentActorRevision(sl, mob), now, auth.messageKey());
            return;
        }
        FieldRecords records = FieldRecords.get(sl);
        if (records == null || records.isReadOnly()) {
            denyWithReason(player, sl, mob, tc, pkt, currentActorRevision(sl, mob), now, "message.magicnpcs.unavailable");
            return;
        }
        FieldRecords.ActorRecord ar = records.peekActor(mob.getUUID());
        if (ar != null && ar.equippedLesson() != null) {
            ar.clearLesson();
            ar.recordEdit(player.getUUID(), now, MagicNpcsConfig.fieldChangeLockTicks(), true);
            records.markModified();
            HostPolicyHooks.irons().ifPresent(h -> h.reconcileNow(mob, ReconcileReason.MANUAL_SCHOOL));
        }
        tc.page = TomeProtocol.Page.INSPECT;
        refreshContext(player, sl, tc, pkt.sequence(), now, TomeProtocol.ResultCode.COMPLETED,
                "message.magicnpcs.lesson.removed", List.of());
    }

    private static void handleSetSchoolConfirm(ServerPlayer player, ServerLevel sl, Mob mob, TomeContext tc,
                                               TomeActionPacket pkt, long now) {
        PendingPreview p = consumeMatchingPreview(tc, TomeProtocol.Action.SET, pkt.targetId());
        if (p == null) {
            refreshContext(player, sl, tc, pkt.sequence(), now, TomeProtocol.ResultCode.STALE,
                    "message.magicnpcs.stale", List.of());
            return;
        }
        ActorPolicy.AuthorityVerdict auth = ActorPolicy.authorizePlayer(
                player, mob, ActorPolicy.ActionKind.ASSIGN_SCHOOL);
        if (!auth.allowed() || !matchesExpectedSettlement(player, sl, mob, p.expectedSettlementId())) {
            denyWithReason(player, sl, mob, tc, pkt, currentActorRevision(sl, mob), now,
                    auth.messageKey() != null ? auth.messageKey() : "message.magicnpcs.teacher.authority");
            return;
        }
        ResourceLocation schoolId = ResourceLocation.tryParse(p.targetActionId());
        HostPolicyHooks.IronsHook irons = HostPolicyHooks.irons().orElse(null);
        if (schoolId == null || irons == null || !irons.applyManualSchool(
                mob, schoolId, MagicNpcSchoolChangedEvent.ChangeSource.TOME)) {
            denyWithReason(player, sl, mob, tc, pkt, currentActorRevision(sl, mob), now, "message.magicnpcs.no_spells");
            return;
        }
        recordActorEditLock(sl, mob, player.getUUID(), now);
        sl.playSound(null, mob.blockPosition(), SoundEvents.EXPERIENCE_ORB_PICKUP, SoundSource.PLAYERS, 0.45F, 1.15F);
        tc.page = TomeProtocol.Page.INSPECT;
        refreshContext(player, sl, tc, pkt.sequence(), now, TomeProtocol.ResultCode.COMPLETED,
                "message.magicnpcs.school.set", List.of(schoolId.getPath()));
    }

    private static void handleStopCastingConfirm(ServerPlayer player, ServerLevel sl, Mob mob, TomeContext tc,
                                                 TomeActionPacket pkt, long now) {
        PendingPreview p = consumeMatchingPreview(tc, TomeProtocol.Action.STOP, pkt.targetId());
        if (p == null) {
            refreshContext(player, sl, tc, pkt.sequence(), now, TomeProtocol.ResultCode.STALE,
                    "message.magicnpcs.stale", List.of());
            return;
        }
        ActorPolicy.AuthorityVerdict auth = ActorPolicy.authorizePlayer(
                player, mob, ActorPolicy.ActionKind.STOP_CASTING);
        if (!auth.allowed() || !matchesExpectedSettlement(player, sl, mob, p.expectedSettlementId())) {
            denyWithReason(player, sl, mob, tc, pkt, currentActorRevision(sl, mob), now,
                    auth.messageKey() != null ? auth.messageKey() : "message.magicnpcs.teacher.authority");
            return;
        }
        HostPolicyHooks.irons().ifPresent(h -> h.stopManualCasting(mob, MagicNpcSchoolChangedEvent.ChangeSource.TOME));
        recordActorEditLock(sl, mob, player.getUUID(), now);
        tc.page = TomeProtocol.Page.INSPECT;
        refreshContext(player, sl, tc, pkt.sequence(), now, TomeProtocol.ResultCode.COMPLETED,
                "message.magicnpcs.guard.paused", List.of());
    }

    private static void handleReturnToAutoConfirm(ServerPlayer player, ServerLevel sl, Mob mob, TomeContext tc,
                                                  TomeActionPacket pkt, long now) {
        PendingPreview p = consumeMatchingPreview(tc, TomeProtocol.Action.AUTO, pkt.targetId());
        if (p == null) {
            refreshContext(player, sl, tc, pkt.sequence(), now, TomeProtocol.ResultCode.STALE,
                    "message.magicnpcs.stale", List.of());
            return;
        }
        ActorPolicy.AuthorityVerdict auth = ActorPolicy.authorizePlayer(
                player, mob, ActorPolicy.ActionKind.RETURN_TO_AUTO);
        if (!auth.allowed() || !matchesExpectedSettlement(player, sl, mob, p.expectedSettlementId())) {
            denyWithReason(player, sl, mob, tc, pkt, currentActorRevision(sl, mob), now,
                    auth.messageKey() != null ? auth.messageKey() : "message.magicnpcs.teacher.authority");
            return;
        }
        HostPolicyHooks.irons().ifPresent(h -> h.returnToAuto(mob, MagicNpcSchoolChangedEvent.ChangeSource.TOME));
        recordActorEditLock(sl, mob, player.getUUID(), now);
        tc.page = TomeProtocol.Page.INSPECT;
        refreshContext(player, sl, tc, pkt.sequence(), now, TomeProtocol.ResultCode.COMPLETED,
                "message.magicnpcs.manual.auto", List.of());
    }

    // --- C2S TeacherHint (MCA: Conversations cinematic read-only exception, §9 R14) --------------

    public static void handleTeacherHint(ServerPlayer player, UUID villagerUuid) {
        if (player == null || villagerUuid == null || !(player.level() instanceof ServerLevel sl)
                || ActorPolicy.isFakePlayer(player) || player.isSpectator()) {
            return;
        }
        long now = gameTime(sl);
        Long last = LAST_TEACHER_HINT_TICK.get(player.getUUID());
        if (last != null && (now - last) < TEACHER_HINT_INTERVAL) {
            return; // 1 per 20 ticks throttle (§9 R14).
        }
        LAST_TEACHER_HINT_TICK.put(player.getUUID(), now);

        if (!player.getItemInHand(InteractionHand.MAIN_HAND).is(MagicNpcsItems.SCHOOL_TOME.get())) {
            return;
        }
        Entity ent = sl.getEntity(villagerUuid);
        if (!(ent instanceof Mob mob) || !mob.isAlive() || mob.level() != sl) {
            return;
        }
        // Require the host interaction genuinely belongs to this player (§9 R14)!
        boolean talkingToThisPlayer = HostPolicyHooks.mca()
                .map(h -> h.isOperational() && h.isInteractingWith(mob, player.getUUID()))
                .orElse(false);
        if (!talkingToThisPlayer) {
            return;
        }

        List<ResourceLocation> offered = offeredTeacherSubjects(sl, mob);
        if (offered.isEmpty()) {
            player.displayClientMessage(Component.translatable("message.magicnpcs.hint.none"), false);
            return;
        }
        // Show up to 2 relevant subjects + "Use your Tome after we finish talking." (§9 R14).
        if (offered.size() == 1) {
            player.displayClientMessage(Component.translatable("message.magicnpcs.hint.one",
                    Component.translatable(lessonTitleKey(offered.get(0)))), false);
        } else {
            player.displayClientMessage(Component.translatable("message.magicnpcs.hint.two",
                    Component.translatable(lessonTitleKey(offered.get(0))),
                    Component.translatable(lessonTitleKey(offered.get(1)))), false);
        }
    }

    // --- DTO Builders (§5 R06 exact layouts & reason precedence) ---------------------------------

    private static TomeProtocol.TomeDto buildFieldNotesDto(ServerPlayer player, ServerLevel sl, int pageIndex) {
        FieldRecords records = FieldRecords.get(sl);
        FieldRecords.PlayerRecord pr = records == null ? null : records.peekPlayer(player.getUUID());
        boolean acceptHelp = pr != null && pr.acceptHelp();
        boolean ironsLoaded = IronsCompat.isLoaded() && MagicNpcsConfig.spellcastingEnabled();

        List<TomeProtocol.RowDto> allRows = new ArrayList<>();
        BlockPos station = InstructionService.findStudyStation(player);
        boolean hasStudyMats = player.isCreative()
                || (InstructionService.hasItems(player.getInventory(), Items.BOOK, 1)
                && InstructionService.hasItems(player.getInventory(), Items.LAPIS_LAZULI, 1));

        for (LessonDefinition def : TrainingCatalog.current().orderedEnabledLessons()) {
            if (def.isMagical() && !ironsLoaded) {
                continue; // Show missing-dependency summary in place of 6 unusable cards (§6 R07).
            }
            boolean known = def.starting() || (pr != null && pr.knows(def.id()));
            boolean canStudy = !known && def.isMagical() && MagicNpcsConfig.fieldEnabled()
                    && MagicNpcsConfig.fieldMagicalLessons() && MagicNpcsConfig.fieldIndependentStudy()
                    && station != null && hasStudyMats;
            String disabledKey = "";
            if (!known && def.isMagical()) {
                if (!MagicNpcsConfig.fieldIndependentStudy()) {
                    disabledKey = "message.magicnpcs.study.disabled";
                } else if (station == null || !hasStudyMats) {
                    disabledKey = "message.magicnpcs.short.study";
                }
            }
            allRows.add(new TomeProtocol.RowDto(
                    def.id().toString(), def.titleKey(), def.descriptionKey(),
                    def.icon().toString(),
                    known ? TomeProtocol.Action.INSPECT : TomeProtocol.Action.PREVIEW,
                    known || canStudy, false, known, false, disabledKey, List.of()));
        }

        int totalPages = Math.max(1, (allRows.size() + ROWS_PER_PAGE - 1) / ROWS_PER_PAGE);
        int clampedPage = Math.max(0, Math.min(totalPages - 1, pageIndex));
        int from = clampedPage * ROWS_PER_PAGE;
        int to = Math.min(allRows.size(), from + ROWS_PER_PAGE);
        List<TomeProtocol.RowDto> slice = from < to ? allRows.subList(from, to) : List.of();

        int caps = (ironsLoaded ? TomeProtocol.CAP_IRONS_ACTIVE : 0)
                | (acceptHelp ? TomeProtocol.CAP_ACCEPT_HELP : 0)
                | (MagicNpcsConfig.fieldEnabled() ? TomeProtocol.CAP_FIELD_ENABLED : 0);

        String statusKey = !ironsLoaded ? "message.magicnpcs.no_iron" : "message.magicnpcs.first_visit";
        BridgeStatus mcaStatus = BridgeStatus.get("mca");
        if (mcaStatus != null && mcaStatus.state() == BridgeStatus.State.DISABLED) {
            statusKey = "message.magicnpcs.mca.disabled_summary";
        }

        long progressEnd = InstructionService.activeCourseEndTick(player.getUUID());
        return new TomeProtocol.TomeDto(
                TomeProtocol.Page.FIELD_NOTES, clampedPage, totalPages,
                "gui.magicnpcs.field_notes", "", "", "", "", "", false,
                0, MagicNpcsConfig.fieldSupplyLimit(), 0, 0, 0,
                statusKey, List.of(), "", caps, slice, null,
                progressEnd, progressEnd > 0 ? "gui.magicnpcs.progress.studying" : "");
    }

    private static TomeProtocol.TomeDto buildActorDto(ServerPlayer player, ServerLevel sl, Mob mob, TomeContext tc) {
        if (tc.page == TomeProtocol.Page.CONFIRM && tc.preview != null) {
            return buildConfirmDto(player, sl, mob, tc);
        }
        long now = gameTime(sl);
        FieldRecords records = FieldRecords.get(sl);
        FieldRecords.ActorRecord ar = records == null ? null : records.peekActor(mob.getUUID());
        FieldRecords.PlayerRecord pr = records == null ? null : records.peekPlayer(player.getUUID());
        boolean ironsLoaded = IronsCompat.isLoaded() && MagicNpcsConfig.spellcastingEnabled();

        // Compute capabilities strictly from server authority.
        int caps = 0;
        if (ironsLoaded) caps |= TomeProtocol.CAP_IRONS_ACTIVE;
        if (pr != null && pr.acceptHelp()) caps |= TomeProtocol.CAP_ACCEPT_HELP;
        if (MagicNpcsConfig.fieldEnabled()) caps |= TomeProtocol.CAP_FIELD_ENABLED;
        if (player.hasPermissions(MagicNpcsConfig.schoolCommandPermissionLevel())) caps |= TomeProtocol.CAP_IS_OPERATOR;

        boolean canEditSchool = ironsLoaded && MagicNpcsConfig.SCHOOLS_ENABLED.get()
                && ActorPolicy.authorizePlayer(player, mob, ActorPolicy.ActionKind.ASSIGN_SCHOOL).allowed();
        boolean canEditTrain = MagicNpcsConfig.fieldEnabled()
                && ActorPolicy.authorizePlayer(player, mob, ActorPolicy.ActionKind.TEACH_PRACTICAL).allowed();
        boolean canSupply = MagicNpcsConfig.fieldEnabled() && MagicNpcsConfig.fieldPracticalCare()
                && ActorPolicy.authorizePlayer(player, mob, ActorPolicy.ActionKind.SUPPLY_WRAPS).allowed()
                && ar != null && ar.equippedLesson() != null
                && Optional.ofNullable(TrainingCatalog.current().lesson(ar.equippedLesson()))
                        .map(LessonDefinition::isPractical).orElse(false);

        if (canEditSchool) {
            caps |= TomeProtocol.CAP_CAN_SCHOOLS | TomeProtocol.CAP_CAN_STOP | TomeProtocol.CAP_CAN_AUTO;
        }
        if (canEditTrain || !offeredTeacherSubjects(sl, mob).isEmpty()) {
            caps |= TomeProtocol.CAP_CAN_LESSONS;
        }
        if (canSupply) {
            caps |= TomeProtocol.CAP_CAN_SUPPLY;
        }
        if (canEditTrain && ar != null && ar.equippedLesson() != null) {
            caps |= TomeProtocol.CAP_CAN_REMOVE_LESSON;
        }
        if (ironsLoaded && MagicNpcsConfig.fieldMagicalLessons()
                && ActorPolicy.checkEligibility(mob, true).allowed()
                && HostPolicyHooks.irons().map(h -> !h.effectiveInstalledSpells(mob).isEmpty()).orElse(false)) {
            caps |= TomeProtocol.CAP_CAN_WATCH;
        }

        String roleKey = resolveRoleDisplayKey(mob);
        String sourceKey = resolveSourceDisplayKey(mob);
        String schoolDisp = resolveSchoolDisplay(mob);
        String lessonKey = (ar != null && ar.equippedLesson() != null) ? lessonTitleKey(ar.equippedLesson()) : "";
        boolean demonstrated = ar != null && ar.demonstrated();
        int wraps = ar != null ? ar.wrapUses() : 0;
        int wrapsCap = MagicNpcsConfig.fieldSupplyLimit();

        // Rounded-down mana & rounded-up longest relevant cooldown (§5 R06).
        int manaCur = 0;
        int manaMax = 0;
        int longestCdSec = 0;
        HostPolicyHooks.IronsHook ih = HostPolicyHooks.irons().orElse(null);
        if (ironsLoaded && ih != null && ih.hasManaAttributes(mob)) {
            manaCur = (int) Math.floor(ih.currentMana(mob));
            manaMax = (int) Math.floor(ih.maxMana(mob));
        }
        if (records != null) {
            FieldRecords.EconomyRecord econ = records.peekEconomy(mob.getUUID());
            if (econ != null) {
                long maxRem = econ.longestRelevantCooldown(now);
                if (maxRem > 0L) {
                    longestCdSec = (int) ((maxRem + 19L) / 20L);
                }
            }
        }

        String statusKey = resolveStatusReasonPrecedence(player, sl, mob, ar, ironsLoaded);
        String speechKey = resolveVillagerSpeechKey(player, sl, mob);
        String likelyAction = resolveLikelyActionKey(mob, ar);

        List<TomeProtocol.RowDto> allRows = switch (tc.page) {
            case SCHOOLS -> buildSchoolRows(mob);
            case LESSONS -> buildLessonRows(player, sl, mob, ar, pr, canEditTrain, ironsLoaded);
            default -> List.of();
        };

        int totalPages = Math.max(1, (allRows.size() + ROWS_PER_PAGE - 1) / ROWS_PER_PAGE);
        int clampedPage = Math.max(0, Math.min(totalPages - 1, tc.pageIndex));
        int from = clampedPage * ROWS_PER_PAGE;
        int to = Math.min(allRows.size(), from + ROWS_PER_PAGE);
        List<TomeProtocol.RowDto> slice = from < to ? allRows.subList(from, to) : List.of();

        long progressEnd = InstructionService.activeCourseEndTick(player.getUUID());
        return new TomeProtocol.TomeDto(
                tc.page, clampedPage, totalPages,
                mob.getName().getString(), roleKey, sourceKey, schoolDisp,
                likelyAction, lessonKey, demonstrated, wraps, wrapsCap,
                manaCur, manaMax, longestCdSec, statusKey, List.of(), speechKey,
                caps, slice, null, progressEnd,
                progressEnd > 0 ? "gui.magicnpcs.progress.active" : "");
    }

    private static TomeProtocol.TomeDto buildConfirmDto(ServerPlayer player, ServerLevel sl, Mob mob, TomeContext tc) {
        TomeProtocol.PreviewDto p = tc.preview.dto();
        return new TomeProtocol.TomeDto(
                TomeProtocol.Page.CONFIRM, 0, 1,
                mob == null ? "gui.magicnpcs.field_notes" : mob.getName().getString(),
                mob == null ? "" : resolveRoleDisplayKey(mob), "", "", "", "", false,
                0, MagicNpcsConfig.fieldSupplyLimit(), 0, 0, 0,
                "", List.of(), "", 0, List.of(), p, 0L, "");
    }

    private static List<TomeProtocol.RowDto> buildSchoolRows(Mob mob) {
        HostPolicyHooks.IronsHook ih = HostPolicyHooks.irons().orElse(null);
        if (ih == null || !ih.isLoaded()) {
            return List.of();
        }
        List<ResourceLocation> allowed = MagicNpcsConfig.allowedSchoolIds();
        ResourceLocation current = SchoolData.getSchool(mob);

        // Compute the next valid school in configured cycle order for highlight (§5 R06 Sneak+use!).
        ResourceLocation nextHighlight = null;
        int startIdx = current == null ? 0 : (allowed.indexOf(current) + 1) % Math.max(1, allowed.size());
        for (int i = 0; i < allowed.size(); i++) {
            ResourceLocation cand = allowed.get((startIdx + i) % allowed.size());
            if (!cand.equals(current) && ih.isSchoolUsable(mob, cand)) {
                nextHighlight = cand;
                break;
            }
        }

        List<TomeProtocol.RowDto> rows = new ArrayList<>(allowed.size());
        for (ResourceLocation sid : allowed) {
            boolean usable = ih.isSchoolUsable(mob, sid);
            List<String> previewSpells = usable ? ih.previewSchoolSpells(mob, sid, 4) : List.of();
            rows.add(new TomeProtocol.RowDto(
                    "set:" + sid,
                    "school." + sid.getNamespace() + "." + sid.getPath(),
                    sid.toString(),
                    "magicnpcs:textures/gui/tome/teach.png",
                    TomeProtocol.Action.PREVIEW,
                    usable,
                    sid.equals(nextHighlight),
                    sid.equals(current),
                    false,
                    usable ? "" : "message.magicnpcs.no_spells",
                    previewSpells));
        }
        return rows;
    }

    private static List<TomeProtocol.RowDto> buildLessonRows(ServerPlayer player, ServerLevel sl, Mob mob,
                                                             FieldRecords.ActorRecord ar, FieldRecords.PlayerRecord pr,
                                                             boolean canEditTrain, boolean ironsLoaded) {
        List<TomeProtocol.RowDto> rows = new ArrayList<>();
        ResourceLocation equipped = ar == null ? null : ar.equippedLesson();

        // 1. Subjects this actor can TEACH the player (Learn / Review).
        for (ResourceLocation offeredId : offeredTeacherSubjects(sl, mob)) {
            LessonDefinition def = TrainingCatalog.current().lesson(offeredId);
            if (def == null || (def.isMagical() && !ironsLoaded)) {
                continue;
            }
            boolean known = def.starting() || (pr != null && pr.knows(def.id()));
            ActorPolicy.ActionKind act = def.isMagical()
                    ? ActorPolicy.ActionKind.LEARN_MAGICAL : ActorPolicy.ActionKind.LEARN_PRACTICAL;
            ActorPolicy.AuthorityVerdict v = ActorPolicy.authorizePlayer(player, mob, act);
            rows.add(new TomeProtocol.RowDto(
                    "learn:" + def.id(),
                    def.titleKey(),
                    known ? "gui.magicnpcs.action.review" : "gui.magicnpcs.action.learn",
                    def.icon().toString(),
                    TomeProtocol.Action.PREVIEW,
                    v.allowed(),
                    !known && v.allowed(),
                    known,
                    false,
                    v.allowed() ? "" : (v.messageKey() != null ? v.messageKey() : "message.magicnpcs.teacher.trust"),
                    List.of()));
        }

        // 2. Player's known subjects that can be TAUGHT to this helper.
        if (canEditTrain) {
            for (LessonDefinition def : TrainingCatalog.current().orderedEnabledLessons()) {
                if (def.isMagical() && !ironsLoaded) {
                    continue;
                }
                boolean playerKnows = def.starting() || (pr != null && pr.knows(def.id()));
                if (!playerKnows) {
                    continue;
                }
                String compatErr = checkLessonCompatibleWithHelper(mob, def);
                boolean isEquipped = def.id().equals(equipped);
                List<String> extraHints = List.of();
                if ("message.magicnpcs.lesson.needs_spell".equals(compatErr) && def.spell() != null) {
                    HostPolicyHooks.IronsHook ih = HostPolicyHooks.irons().orElse(null);
                    if (ih != null && ih.isLoaded()) {
                        List<ResourceLocation> schools = ih.compatibleSchoolsForSpell(mob, def.spell());
                        if (!schools.isEmpty()) {
                            List<String> names = new ArrayList<>(Math.min(schools.size(), 6));
                            for (int i = 0; i < Math.min(schools.size(), 6); i++) {
                                ResourceLocation s = schools.get(i);
                                names.add("school." + s.getNamespace() + "." + s.getPath());
                            }
                            extraHints = names;
                        }
                    }
                }
                rows.add(new TomeProtocol.RowDto(
                        "teach:" + def.id(),
                        def.titleKey(),
                        isEquipped ? "gui.magicnpcs.status.equipped"
                                : (equipped != null ? "gui.magicnpcs.action.replace" : "gui.magicnpcs.action.teach"),
                        def.icon().toString(),
                        TomeProtocol.Action.PREVIEW,
                        compatErr == null && !isEquipped,
                        false,
                        isEquipped,
                        isEquipped && ar != null && ar.demonstrated(),
                        compatErr == null ? "" : compatErr,
                        extraHints));
            }
        }
        return rows;
    }

    /**
     * Exact §5 R06 displayed-reason precedence chain:
     * Unavailable -> identity/dependency unsafe -> master/type/namespace disabled -> authority ->
     * age/duty -> stopped by hand -> authored restriction -> missing Iron's -> missing knowledge/supplies ->
     * no compatible spells -> focus -> ready.
     */
    private static String resolveStatusReasonPrecedence(ServerPlayer player, ServerLevel sl, Mob mob,
                                                        FieldRecords.ActorRecord ar, boolean ironsLoaded) {
        if (!mob.isAlive() || mob.isRemoved()) return "message.magicnpcs.unavailable";
        ActorPolicy.EligibilityVerdict elig = ActorPolicy.checkEligibility(mob, false);
        if (!elig.allowed()) {
            return elig.messageKey() != null ? elig.messageKey() : "message.magicnpcs.unavailable";
        }
        ActorPolicy.AuthorityVerdict editAuth = ActorPolicy.authorizePlayer(
                player, mob, ActorPolicy.ActionKind.TEACH_PRACTICAL);
        if (!editAuth.allowed() && editAuth.messageKey() != null) {
            return editAuth.messageKey();
        }
        if (SchoolData.mode(mob) == SchoolData.Mode.MANUAL_DISABLED) {
            return "message.magicnpcs.guard.paused";
        }
        LoadoutResolution lr = LoadoutManager.peek(mob);
        if (lr.isPresent() && !lr.loadout().allowTraining()
                && !player.hasPermissions(MagicNpcsConfig.schoolCommandPermissionLevel())) {
            return "message.magicnpcs.authored_restricted";
        }
        if (!ironsLoaded) {
            return "message.magicnpcs.no_iron";
        }
        boolean hasPractical = false;
        if (ar != null && ar.equippedLesson() != null) {
            LessonDefinition eq = TrainingCatalog.current().lesson(ar.equippedLesson());
            if (eq != null && eq.isPractical()) {
                hasPractical = true;
                if (ar.wrapUses() <= 0) {
                    return "message.magicnpcs.care.empty";
                }
            }
        }
        HostPolicyHooks.IronsHook ih = HostPolicyHooks.irons().orElse(null);
        if (ih != null && !hasPractical && (lr.isPresent() || SchoolData.getSchool(mob) != null)
                && ih.effectiveInstalledSpells(mob).isEmpty()) {
            return "message.magicnpcs.no_spells";
        }
        if (ih != null && MagicNpcsConfig.REQUIRE_SPELL_FOCUS.get() && !ih.holdsSpellFocus(mob)) {
            ResourceLocation sc = SchoolData.getSchool(mob);
            if (sc == null || !MagicNpcsConfig.SCHOOLS_SCHOOL_AWARE_FOCUS.get() || !ih.holdsSchoolFocus(mob, sc)) {
                return "message.magicnpcs.focus_missing";
            }
        }
        return "message.magicnpcs.care.ready";
    }

    /** Reserve villager speech strictly for MCA actors who can speak (§10 Language Contract). */
    private static String resolveVillagerSpeechKey(ServerPlayer player, ServerLevel sl, Mob mob) {
        if (ActorPolicy.classify(mob) != ActorPolicy.SubjectClass.MCA_RESIDENT) {
            return "";
        }
        HostPolicyHooks.McaHook mca = HostPolicyHooks.mca().orElse(null);
        if (mca == null || !mca.isOperational() || !mca.isVerifiedAdultResident(mob)) {
            return "";
        }
        if (mca.isGuard(mob)) {
            if (SchoolData.mode(mob) == SchoolData.Mode.MANUAL_DISABLED) {
                return "message.magicnpcs.guard.paused";
            }
            com.otectus.magicnpcs.core.caster.ManagedCasterState st =
                    com.otectus.magicnpcs.core.caster.ManagedCasterState.peek(mob);
            if (st != null && st.lastSafetyBlockTick() > Long.MIN_VALUE
                    && (gameTime(sl) - st.lastSafetyBlockTick()) <= 100L) {
                return "message.magicnpcs.guard.blocked";
            }
        }
        if (mca.moodValue(mob) < MagicNpcsConfig.mcaMinTeachingMood()) {
            return "message.magicnpcs.teacher.low_mood";
        }
        ResourceLocation pers = mca.personalityId(mob);
        if (ResourceLocation.fromNamespaceAndPath("mca", "anxious").equals(pers)) {
            return "message.magicnpcs.teacher.anxious";
        }
        if (ResourceLocation.fromNamespaceAndPath("mca", "upbeat").equals(pers)) {
            return "message.magicnpcs.teacher.upbeat";
        }
        if (mca.isImmediateFamily(sl, mob, player.getUUID())) {
            return "message.magicnpcs.teacher.family";
        }
        if (mca.homeHasBuilding(mob, "library")) {
            return "message.magicnpcs.teacher.library";
        }
        if (mca.homeHasBuilding(mob, "armory")) {
            return "message.magicnpcs.teacher.armory";
        }
        return "message.magicnpcs.teacher.ready";
    }

    // --- Helper queries --------------------------------------------------------------------------

    /** Subjects offered by {@code mob} as a teacher: profession subjects + equipped demonstrated lesson (§8 R11). */
    public static List<ResourceLocation> offeredTeacherSubjects(ServerLevel sl, Mob mob) {
        Set<ResourceLocation> out = new LinkedHashSet<>();
        ResourceLocation prof = null;
        boolean hasArmory = false;
        ActorPolicy.SubjectClass cls = ActorPolicy.classify(mob);
        if (cls == ActorPolicy.SubjectClass.MCA_RESIDENT) {
            HostPolicyHooks.McaHook mca = HostPolicyHooks.mca().orElse(null);
            if (mca != null && mca.isOperational() && mca.isVerifiedAdultResident(mob)
                    && !mca.isExcludedSpecialProfession(mob) && MagicNpcsConfig.mcaMentors()) {
                prof = mca.professionId(mob);
                hasArmory = MagicNpcsConfig.mcaBuildingBenefits() && mca.homeHasBuilding(mob, "armory");
            }
        } else if (cls == ActorPolicy.SubjectClass.VANILLA_VILLAGER && mob instanceof Villager v && !v.isBaby()) {
            prof = BuiltInRegistries.VILLAGER_PROFESSION.getKey(v.getVillagerData().getProfession());
        }
        if (prof != null) {
            out.addAll(TrainingCatalog.current().teacherSubjectsForProfession(prof, hasArmory));
        }
        FieldRecords records = FieldRecords.get(sl);
        FieldRecords.ActorRecord ar = records == null ? null : records.peekActor(mob.getUUID());
        if (ar != null && ar.equippedLesson() != null && ar.demonstrated()
                && TrainingCatalog.current().lesson(ar.equippedLesson()) != null) {
            out.add(ar.equippedLesson());
        }
        return List.copyOf(out);
    }

    /** Check whether {@code def} is compatible with {@code mob}'s role and resolved spells (§6 R07). */
    public static String checkLessonCompatibleWithHelper(Mob mob, LessonDefinition def) {
        if (def.isPractical()) {
            if (!MagicNpcsConfig.fieldPracticalCare()) {
                return "message.magicnpcs.unavailable";
            }
            if (!ActorPolicy.checkEligibility(mob, false).allowed()) {
                return "message.magicnpcs.unavailable";
            }
            return null;
        }
        if (!IronsCompat.isLoaded() || !MagicNpcsConfig.fieldMagicalLessons()) {
            return "message.magicnpcs.no_iron";
        }
        // Civilians cannot receive offensive attack lessons (§8 R10/R11).
        if (def.action().isOffensiveShot()) {
            ActorPolicy.SubjectClass cls = ActorPolicy.classify(mob);
            if (cls == ActorPolicy.SubjectClass.MCA_RESIDENT) {
                boolean isGuard = HostPolicyHooks.mca().map(h -> h.isOperational() && h.isGuard(mob)).orElse(false);
                if (!isGuard) {
                    return "message.magicnpcs.role.no_offense";
                }
            }
        }
        HostPolicyHooks.IronsHook ih = HostPolicyHooks.irons().orElse(null);
        if (ih == null || !ih.isLoaded()) {
            return "message.magicnpcs.no_iron";
        }
        if (def.spell() == null || !ih.isSpellAllowedAndCastable(def.spell())) {
            return "message.magicnpcs.no_spells";
        }
        // Check if mob already has the spell installed, OR if a generated/manual school caster can
        // legally substitute it into the last sampled slot without displacing a civilian's sole support (§6 R07).
        if (!ih.effectiveInstalledSpells(mob).contains(def.spell())
                && !ih.canSubstituteLessonSpellInCurrentSchool(mob, def.spell())) {
            return "message.magicnpcs.lesson.needs_spell";
        }
        return null;
    }

    private static String resolveRoleDisplayKey(Mob mob) {
        ActorPolicy.SubjectClass cls = ActorPolicy.classify(mob);
        if (cls == ActorPolicy.SubjectClass.MCA_RESIDENT) {
            ResourceLocation prof = HostPolicyHooks.mca().map(h -> h.professionId(mob)).orElse(null);
            ResidentRole role = TrainingCatalog.current().roleForProfession(prof);
            if (role != null) {
                return "role.magicnpcs." + role.id().getPath();
            }
            return "role.magicnpcs.resident";
        }
        if (cls == ActorPolicy.SubjectClass.RECRUIT) return "role.magicnpcs.recruit";
        if (cls == ActorPolicy.SubjectClass.VANILLA_VILLAGER) return "role.magicnpcs.villager";
        return "role.magicnpcs.npc";
    }

    private static String resolveSourceDisplayKey(Mob mob) {
        if (SchoolData.mode(mob) == SchoolData.Mode.MANUAL_DISABLED) return "gui.magicnpcs.status.stopped";
        if (SchoolData.mode(mob) == SchoolData.Mode.MANUAL_SCHOOL) return "gui.magicnpcs.source.manual";
        LoadoutResolution lr = LoadoutManager.peek(mob);
        if (lr.isPresent()) return "gui.magicnpcs.source.loadout";
        if (SchoolData.getSchool(mob) != null) return "gui.magicnpcs.source.generated";
        return "gui.magicnpcs.source.village";
    }

    private static String resolveSchoolDisplay(Mob mob) {
        if (SchoolData.mode(mob) == SchoolData.Mode.MANUAL_DISABLED) {
            return ""; // §5 R06: do not display an active datapack beneath an effective manual stop!
        }
        ResourceLocation sc = SchoolData.getSchool(mob);
        if (sc != null) {
            return "school." + sc.getNamespace() + "." + sc.getPath();
        }
        return "gui.magicnpcs.source.village";
    }

    private static String resolveLikelyActionKey(Mob mob, FieldRecords.ActorRecord ar) {
        if (ar != null && ar.equippedLesson() != null) {
            LessonDefinition def = TrainingCatalog.current().lesson(ar.equippedLesson());
            if (def != null) {
                return def.descriptionKey();
            }
        }
        if (SchoolData.mode(mob) == SchoolData.Mode.MANUAL_DISABLED) {
            return "message.magicnpcs.guard.paused";
        }
        return "message.magicnpcs.care.ready";
    }

    private static String describeCurrentSchoolKey(Mob mob) {
        if (SchoolData.mode(mob) == SchoolData.Mode.MANUAL_DISABLED) return "gui.magicnpcs.status.stopped";
        ResourceLocation sc = SchoolData.getSchool(mob);
        return sc != null ? sc.toString() : "gui.magicnpcs.source.default";
    }

    private static String lessonTitleKey(ResourceLocation lessonId) {
        LessonDefinition def = TrainingCatalog.current().lessonIncludingDisabled(lessonId);
        return def != null ? def.titleKey() : "lesson." + lessonId.getNamespace() + "." + lessonId.getPath() + ".title";
    }

    private static UUID currentGuardSettlement(ServerPlayer player, ServerLevel sl, Mob mob) {
        if (ActorPolicy.classify(mob) != ActorPolicy.SubjectClass.MCA_RESIDENT) return null;
        boolean isGuard = HostPolicyHooks.mca().map(h -> h.isOperational() && h.isGuard(mob)).orElse(false);
        if (!isGuard) return null;
        return HostPolicyHooks.kingdoms()
                .map(k -> k.checkGuardEditAuthority(player, sl, mob).settlementId())
                .orElse(null);
    }

    private static boolean matchesExpectedSettlement(ServerPlayer player, ServerLevel sl, Mob mob, UUID expected) {
        if (expected == null) return true;
        HostPolicyHooks.KingdomsHook kh = HostPolicyHooks.kingdoms().orElse(null);
        if (kh == null) return false;
        var res = kh.checkGuardEditAuthority(player, sl, mob);
        return !res.blocked() && expected.equals(res.settlementId());
    }

    private static void recordActorEditLock(ServerLevel sl, Mob mob, UUID editorId, long now) {
        FieldRecords records = FieldRecords.get(sl);
        if (records != null && !records.isReadOnly()) {
            FieldRecords.ActorRecord ar = records.getOrCreateActor(
                    mob.getUUID(), ActorPolicy.identityDomain(mob), sl.getSeed(), now);
            ar.recordEdit(editorId, now, MagicNpcsConfig.fieldChangeLockTicks(), true);
            records.markModified();
        }
    }

    private static long currentActorRevision(ServerLevel sl, Mob mob) {
        FieldRecords records = FieldRecords.get(sl);
        FieldRecords.ActorRecord ar = records == null ? null : records.peekActor(mob.getUUID());
        return ar == null ? 0L : ar.revision();
    }

    private static PendingPreview consumeMatchingPreview(TomeContext tc, TomeProtocol.Action action, String targetId) {
        PendingPreview p = tc.preview;
        tc.preview = null; // Single-use preview (§5 R06)
        if (p == null || p.confirmAction() != action || !p.targetActionId().equals(targetId)) {
            return null;
        }
        return p;
    }

    private static boolean isMutationAction(TomeProtocol.Action a) {
        return switch (a) {
            case LEARN, STUDY, TEACH, SUPPLY, REMOVE, SET, STOP, AUTO, OPT_IN -> true;
            default -> false;
        };
    }

    private static boolean checkThrottle(TomeContext tc, boolean mutation, long now) {
        if (mutation) {
            if (now - tc.mutWindowStart >= 20L) {
                tc.mutWindowStart = now;
                tc.mutCount = 0;
            }
            if (++tc.mutCount > MAX_MUTATIONS_PER_20T) return false;
        } else {
            if (now - tc.readWindowStart >= 20L) {
                tc.readWindowStart = now;
                tc.readCount = 0;
            }
            if (++tc.readCount > MAX_READS_PER_20T) return false;
        }
        return true;
    }

    private static TomeProtocol.Page parsePage(String raw, TomeProtocol.Page fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        return switch (raw.toLowerCase(java.util.Locale.ROOT)) {
            case "field_notes" -> TomeProtocol.Page.FIELD_NOTES;
            case "inspect" -> TomeProtocol.Page.INSPECT;
            case "schools" -> TomeProtocol.Page.SCHOOLS;
            case "lessons" -> TomeProtocol.Page.LESSONS;
            default -> fallback;
        };
    }

    private static InstructionService.CourseCallback courseCallback(UUID expectedToken) {
        return new InstructionService.CourseCallback() {
            @Override
            public void onComplete(ServerPlayer player, InstructionService.CourseKind kind,
                                   ResourceLocation lessonId, UUID actorUuid) {
                TomeContext tc = SESSIONS.get(player.getUUID());
                if (tc == null || !tc.token.equals(expectedToken) || !(player.level() instanceof ServerLevel sl)) {
                    return;
                }
                long now = gameTime(sl);
                String key = kind == InstructionService.CourseKind.TEACH
                        ? "message.magicnpcs.teach.done" : "message.magicnpcs.teacher.done";
                refreshContext(player, sl, tc, tc.lastSequence, now, TomeProtocol.ResultCode.COMPLETED, key, List.of());
            }

            @Override
            public void onCancel(ServerPlayer player, InstructionService.CourseKind kind, String reasonKey) {
                TomeContext tc = SESSIONS.get(player.getUUID());
                if (tc == null || !tc.token.equals(expectedToken) || !(player.level() instanceof ServerLevel sl)) {
                    return;
                }
                long now = gameTime(sl);
                refreshContext(player, sl, tc, tc.lastSequence, now, TomeProtocol.ResultCode.CANCELLED,
                        reasonKey == null ? "message.magicnpcs.moved" : reasonKey, List.of());
            }
        };
    }

    private static void denyWithReason(ServerPlayer player, ServerLevel sl, Mob mob, TomeContext tc,
                                       TomeActionPacket pkt, long liveRev, long now, String reasonKey) {
        sendResult(player, tc, pkt.sequence(), liveRev, now, TomeProtocol.ResultCode.DENIED,
                reasonKey == null ? "message.magicnpcs.unavailable" : reasonKey, List.of(),
                false, buildActorDto(player, sl, mob, tc), 0L);
    }

    private static void refreshContext(ServerPlayer player, ServerLevel sl, TomeContext tc,
                                       int seq, long now, TomeProtocol.ResultCode code,
                                       String msgKey, List<String> args) {
        long rev = 0L;
        TomeProtocol.TomeDto dto;
        if (tc.actorUuid == null) {
            dto = (tc.page == TomeProtocol.Page.CONFIRM && tc.preview != null)
                    ? buildConfirmDto(player, sl, null, tc)
                    : buildFieldNotesDto(player, sl, tc.pageIndex);
        } else {
            Entity ent = sl.getEntity(tc.actorUuid);
            if (!(ent instanceof Mob mob) || !mob.isAlive()) {
                closeContext(player.getUUID(), "message.magicnpcs.unavailable");
                return;
            }
            rev = currentActorRevision(sl, mob);
            dto = buildActorDto(player, sl, mob, tc);
        }
        sendResult(player, tc, seq, rev, now, code, msgKey, args, false, dto,
                InstructionService.activeCourseEndTick(player.getUUID()));
    }

    private static void sendResult(ServerPlayer player, TomeContext tc, int seq, long rev, long now,
                                   TomeProtocol.ResultCode code, String msgKey, List<String> args,
                                   boolean close, TomeProtocol.TomeDto dto, long progressEnd) {
        TomeChannel.sendToPlayer(player, new TomeResultPacket(
                tc.token, seq, TrainingCatalog.current().epoch(), rev, now,
                code, msgKey, args, close, dto, progressEnd));
    }

    private static void sendClose(ServerPlayer player, UUID token, int seq, long now, String msgKey) {
        TomeChannel.sendToPlayer(player, new TomeResultPacket(
                token, seq, TrainingCatalog.current().epoch(), 0L, now,
                TomeProtocol.ResultCode.CLOSE_NOW, msgKey, List.of(), true, null, 0L));
    }

    private static long gameTime(ServerLevel sl) {
        ServerContext ctx = ServerContext.current();
        return ctx != null ? ctx.overworldGameTime() : sl.getGameTime();
    }
}
