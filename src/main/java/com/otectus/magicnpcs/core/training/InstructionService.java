package com.otectus.magicnpcs.core.training;

import com.otectus.magicnpcs.config.MagicNpcsConfig;
import com.otectus.magicnpcs.core.assignment.ActorPolicy;
import com.otectus.magicnpcs.core.assignment.HostPolicyHooks;
import com.otectus.magicnpcs.core.caster.ActionLease;
import com.otectus.magicnpcs.core.caster.ReconcileReason;
import com.otectus.magicnpcs.core.persistence.FieldRecords;
import com.otectus.magicnpcs.core.runtime.ServerContext;
import com.otectus.magicnpcs.registry.MagicNpcsItems;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Timed server-authoritative field instruction, independent study, and helper teaching service
 * (§6 R07, §8 R11–R12).
 *
 * <p>Guarantees:
 * <ul>
 *   <li>At most 1 active course per player and 1 live instruction session per teacher/pupil;</li>
 *   <li>Zero item consumption on cancellation — paper or book+lapis are debited ONLY at verified
 *       completion (waived in Creative);</li>
 *   <li>No movement orders, path leases, spell hooks, mana costs, or practice projectiles;</li>
 *   <li>MCA heart reciprocity marks irreversible receipt BEFORE calling {@code rewardHearts}.</li>
 * </ul>
 */
public final class InstructionService {

    public static final long TEACHER_COOLDOWN_TICKS = 200L;
    public static final long SOCIAL_WINDOW_TICKS = 24_000L;
    public static final double STUDY_STATION_RANGE = 4.0D;
    private static final double STUDY_STATION_RANGE_SQR = STUDY_STATION_RANGE * STUDY_STATION_RANGE;

    public enum CourseKind {
        LEARN,
        STUDY,
        TEACH
    }

    public interface CourseCallback {
        void onComplete(ServerPlayer player, CourseKind kind, ResourceLocation lessonId, UUID actorUuid);
        void onCancel(ServerPlayer player, CourseKind kind, String reasonKey);
    }

    private static final class ActiveCourse {
        final UUID playerUuid;
        final CourseKind kind;
        final ResourceKey<Level> dimension;
        final UUID actorUuid; // teacher (LEARN), pupil (TEACH), null (STUDY)
        final BlockPos stationPos; // lectern/enchanting table (STUDY), null otherwise
        final ResourceLocation lessonId;
        final ActionLease.Token actorLease;
        final long startTick;
        final long endTick;
        final int durationTicks;
        final long expectedActorRevision;
        final int expectedCatalogEpoch;
        final UUID expectedSettlementId;
        final int initialPlayerHurtTime;
        final float initialPlayerHealth;
        final float initialActorHealth;
        final Vec3 initialActorPos;
        final CourseCallback callback;
        boolean playedMidCue;
        long lastAdvancedTick;

        ActiveCourse(UUID playerUuid, CourseKind kind, ResourceKey<Level> dimension,
                     UUID actorUuid, BlockPos stationPos, ResourceLocation lessonId,
                     ActionLease.Token actorLease, long startTick, int durationTicks,
                     long expectedActorRevision, int expectedCatalogEpoch, UUID expectedSettlementId,
                     ServerPlayer player, Mob actor, CourseCallback callback) {
            this.playerUuid = playerUuid;
            this.kind = kind;
            this.dimension = dimension;
            this.actorUuid = actorUuid;
            this.stationPos = stationPos;
            this.lessonId = lessonId;
            this.actorLease = actorLease;
            this.startTick = startTick;
            this.durationTicks = durationTicks;
            this.endTick = startTick + durationTicks;
            this.expectedActorRevision = expectedActorRevision;
            this.expectedCatalogEpoch = expectedCatalogEpoch;
            this.expectedSettlementId = expectedSettlementId;
            this.initialPlayerHurtTime = player.hurtTime;
            this.initialPlayerHealth = player.getHealth();
            this.initialActorHealth = actor == null ? 0.0F : actor.getHealth();
            this.initialActorPos = actor == null ? Vec3.ZERO : actor.position();
            this.callback = callback;
            this.lastAdvancedTick = startTick;
        }
    }

    private static final Map<UUID, ActiveCourse> ACTIVE = new HashMap<>();

    private InstructionService() {}

    public static void clearAll() {
        ServerContext ctx = ServerContext.current();
        if (ctx != null) {
            for (ActiveCourse c : ACTIVE.values()) {
                ctx.leases().release(c.actorLease);
            }
        }
        ACTIVE.clear();
    }

    public static int activeCourseCount() {
        return ACTIVE.size();
    }

    public static boolean hasActiveCourse(UUID playerUuid) {
        return ACTIVE.containsKey(playerUuid);
    }

    public static long activeCourseEndTick(UUID playerUuid) {
        ActiveCourse c = ACTIVE.get(playerUuid);
        return c == null ? 0L : c.endTick;
    }

    public static void cancelCourse(UUID playerUuid, String reasonKey) {
        ActiveCourse c = ACTIVE.remove(playerUuid);
        if (c == null) {
            return;
        }
        ServerContext ctx = ServerContext.current();
        if (ctx != null) {
            ctx.leases().release(c.actorLease);
            ServerPlayer sp = ctx.server().getPlayerList().getPlayer(playerUuid);
            if (sp != null && c.callback != null) {
                c.callback.onCancel(sp, c.kind, reasonKey);
            }
        }
    }

    // --- Duration & station helpers --------------------------------------------------------------

    /** Compute Learn duration (60t default, -20t with MCA library down to 20t floor, §8 & §11). */
    public static int computeLearnDuration(Mob teacher) {
        int base = MagicNpcsConfig.fieldInstructTicks();
        if (teacher != null && ActorPolicy.classify(teacher) == ActorPolicy.SubjectClass.MCA_RESIDENT
                && MagicNpcsConfig.mcaBuildingBenefits()) {
            boolean hasLib = HostPolicyHooks.mca()
                    .map(h -> h.isOperational() && h.homeHasBuilding(teacher, "library"))
                    .orElse(false);
            if (hasLib) {
                return Math.max(20, base - 20);
            }
        }
        return Math.max(20, base);
    }

    /**
     * Find nearest vanilla lectern or enchanting table within 4 blocks with direct sight,
     * deterministic tie-break by squared distance then block position (§6 R07).
     */
    public static BlockPos findStudyStation(ServerPlayer player) {
        if (player == null || !(player.level() instanceof ServerLevel sl)) {
            return null;
        }
        BlockPos origin = player.blockPosition();
        Vec3 eye = player.getEyePosition();
        List<BlockPos> found = new ArrayList<>();
        int r = (int) Math.ceil(STUDY_STATION_RANGE);
        for (int dx = -r; dx <= r; dx++) {
            for (int dy = -r; dy <= r; dy++) {
                for (int dz = -r; dz <= r; dz++) {
                    BlockPos pos = origin.offset(dx, dy, dz);
                    if (!sl.isLoaded(pos)) {
                        continue;
                    }
                    if (pos.distToCenterSqr(eye) > STUDY_STATION_RANGE_SQR) {
                        continue;
                    }
                    BlockState state = sl.getBlockState(pos);
                    if (isStudyStationBlock(state) && hasDirectSightToBlock(sl, player, pos)) {
                        found.add(pos.immutable());
                    }
                }
            }
        }
        if (found.isEmpty()) {
            return null;
        }
        found.sort(Comparator.comparingDouble((BlockPos p) -> p.distToCenterSqr(eye))
                .thenComparingInt(BlockPos::getX)
                .thenComparingInt(BlockPos::getY)
                .thenComparingInt(BlockPos::getZ));
        return found.get(0);
    }

    public static boolean isStudyStationBlock(BlockState state) {
        return state.is(Blocks.LECTERN) || state.is(Blocks.ENCHANTING_TABLE);
    }

    private static boolean hasDirectSightToBlock(ServerLevel sl, ServerPlayer player, BlockPos pos) {
        Vec3 from = player.getEyePosition();
        Vec3 to = Vec3.atCenterOf(pos);
        BlockHitResult hit = sl.clip(new ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player));
        return hit.getType() == HitResult.Type.MISS || hit.getBlockPos().equals(pos);
    }

    // --- Course start entrypoints ----------------------------------------------------------------

    public static long startLearn(ServerPlayer player, Mob teacher, LessonDefinition lesson,
                                  int expectedCatalogEpoch, CourseCallback callback) {
        ServerContext ctx = ServerContext.current();
        if (ctx == null || player == null || teacher == null || lesson == null
                || !(teacher.level() instanceof ServerLevel sl) || ACTIVE.containsKey(player.getUUID())) {
            return -1L;
        }
        long now = ctx.overworldGameTime();
        int duration = computeLearnDuration(teacher);
        ActionLease.Token lease = ctx.leases().tryAcquire(teacher.getUUID(),
                ActionLease.OwnerKind.INSTRUCTION_TEACHER, now, duration + 20L, null, null);
        if (lease == null) {
            return -1L;
        }

        // Start cues: page turn + 2 enchant particles at hand height (§6 & §10 R15).
        sl.playSound(null, teacher.blockPosition(), SoundEvents.BOOK_PAGE_TURN, SoundSource.NEUTRAL, 0.45F, 1.0F);
        spawnHandParticles(sl, teacher, 2);

        ActiveCourse course = new ActiveCourse(player.getUUID(), CourseKind.LEARN, sl.dimension(),
                teacher.getUUID(), null, lesson.id(), lease, now, duration,
                0L, expectedCatalogEpoch, null, player, teacher, callback);
        ACTIVE.put(player.getUUID(), course);
        return course.endTick;
    }

    public static long startStudy(ServerPlayer player, BlockPos stationPos, LessonDefinition lesson,
                                  int expectedCatalogEpoch, CourseCallback callback) {
        ServerContext ctx = ServerContext.current();
        if (ctx == null || player == null || stationPos == null || lesson == null
                || !(player.level() instanceof ServerLevel sl) || ACTIVE.containsKey(player.getUUID())) {
            return -1L;
        }
        long now = ctx.overworldGameTime();
        int duration = MagicNpcsConfig.fieldStudyTicks();
        sl.playSound(null, stationPos, SoundEvents.BOOK_PAGE_TURN, SoundSource.PLAYERS, 0.45F, 1.0F);
        sl.sendParticles(ParticleTypes.ENCHANT,
                stationPos.getX() + 0.5D, stationPos.getY() + 1.1D, stationPos.getZ() + 0.5D,
                2, 0.2D, 0.15D, 0.2D, 0.05D);

        ActiveCourse course = new ActiveCourse(player.getUUID(), CourseKind.STUDY, sl.dimension(),
                null, stationPos.immutable(), lesson.id(), null, now, duration,
                0L, expectedCatalogEpoch, null, player, null, callback);
        ACTIVE.put(player.getUUID(), course);
        return course.endTick;
    }

    public static long startTeach(ServerPlayer player, Mob pupil, LessonDefinition lesson,
                                  long expectedActorRevision, int expectedCatalogEpoch,
                                  UUID expectedSettlementId, CourseCallback callback) {
        ServerContext ctx = ServerContext.current();
        if (ctx == null || player == null || pupil == null || lesson == null
                || !(pupil.level() instanceof ServerLevel sl) || ACTIVE.containsKey(player.getUUID())) {
            return -1L;
        }
        long now = ctx.overworldGameTime();
        int duration = MagicNpcsConfig.fieldTeachTicks();
        ActionLease.Token lease = ctx.leases().tryAcquire(pupil.getUUID(),
                ActionLease.OwnerKind.INSTRUCTION_PUPIL, now, duration + 20L, null, null);
        if (lease == null) {
            return -1L;
        }
        sl.playSound(null, pupil.blockPosition(), SoundEvents.BOOK_PAGE_TURN, SoundSource.NEUTRAL, 0.45F, 1.05F);
        spawnHandParticles(sl, pupil, 2);

        ActiveCourse course = new ActiveCourse(player.getUUID(), CourseKind.TEACH, sl.dimension(),
                pupil.getUUID(), null, lesson.id(), lease, now, duration,
                expectedActorRevision, expectedCatalogEpoch, expectedSettlementId, player, pupil, callback);
        ACTIVE.put(player.getUUID(), course);
        return course.endTick;
    }

    // --- Tick advancement ------------------------------------------------------------------------

    public static void tick(ServerContext ctx) {
        if (ctx == null || ACTIVE.isEmpty()) {
            return;
        }
        MinecraftServer server = ctx.server();
        long now = ctx.overworldGameTime();
        List<ActiveCourse> snapshot = new ArrayList<>(ACTIVE.values());
        for (ActiveCourse course : snapshot) {
            if (course.lastAdvancedTick >= now) {
                continue;
            }
            course.lastAdvancedTick = now;
            String cancelKey = stepCourse(ctx, server, course, now);
            if (cancelKey != null) {
                ACTIVE.remove(course.playerUuid);
                ctx.leases().release(course.actorLease);
                ServerPlayer sp = server.getPlayerList().getPlayer(course.playerUuid);
                if (sp != null && course.callback != null) {
                    course.callback.onCancel(sp, course.kind, cancelKey);
                }
            }
        }
    }

    /** @return null if still running or completed cleanly, or a cancellation translation key on failure. */
    private static String stepCourse(ServerContext ctx, MinecraftServer server, ActiveCourse c, long now) {
        ServerPlayer player = server.getPlayerList().getPlayer(c.playerUuid);
        if (player == null || !player.isAlive() || player.isSpectator()
                || !player.level().dimension().equals(c.dimension)) {
            return "message.magicnpcs.unavailable";
        }
        if (!player.getItemInHand(InteractionHand.MAIN_HAND).is(MagicNpcsItems.SCHOOL_TOME.get())) {
            return "message.magicnpcs.stale";
        }
        if (player.getHealth() < c.initialPlayerHealth || (player.hurtTime > 0 && player.hurtTime > c.initialPlayerHurtTime)) {
            return "message.magicnpcs.teacher.busy";
        }
        if (TrainingCatalog.current().epoch() != c.expectedCatalogEpoch) {
            return "message.magicnpcs.stale";
        }
        ServerLevel sl = server.getLevel(c.dimension);
        if (sl == null) {
            return "message.magicnpcs.unavailable";
        }
        LessonDefinition lesson = TrainingCatalog.current().lesson(c.lessonId);
        if (lesson == null || !MagicNpcsConfig.fieldEnabled()) {
            return "message.magicnpcs.stale";
        }

        if (c.kind == CourseKind.STUDY) {
            if (!sl.isLoaded(c.stationPos) || !isStudyStationBlock(sl.getBlockState(c.stationPos))
                    || c.stationPos.distToCenterSqr(player.getEyePosition()) > STUDY_STATION_RANGE_SQR
                    || !hasDirectSightToBlock(sl, player, c.stationPos)) {
                return "message.magicnpcs.moved";
            }
            if (now >= c.endTick) {
                return completeStudy(sl, player, lesson, c);
            }
            if (!c.playedMidCue && (now - c.startTick) >= 40L) {
                c.playedMidCue = true;
                sl.playSound(null, c.stationPos, SoundEvents.BOOK_PAGE_TURN, SoundSource.PLAYERS, 0.45F, 1.0F);
            }
            return null;
        }

        // LEARN or TEACH requires live actor within 5 blocks, LOS, no damage, no duty conflict.
        Entity ent = sl.getEntity(c.actorUuid);
        if (!(ent instanceof Mob actor) || !actor.isAlive() || actor.isRemoved()
                || actor.level() != sl || actor.isSleeping() || actor.isNoAi()) {
            return "message.magicnpcs.unavailable";
        }
        if (actor.getHealth() < c.initialActorHealth || actor.hurtTime > 0) {
            return "message.magicnpcs.teacher.busy";
        }
        // Cancel if an actor walked away or entered a host activity/combat mid-lesson (§9 R14).
        if (actor.position().distanceToSqr(c.initialActorPos) > 4.0D || actor.getTarget() != null) {
            return "message.magicnpcs.teacher.busy";
        }
        ActorPolicy.ActionKind authAction = c.kind == CourseKind.LEARN
                ? (lesson.isMagical() ? ActorPolicy.ActionKind.LEARN_MAGICAL
                : ActorPolicy.ActionKind.LEARN_PRACTICAL)
                : (lesson.isMagical() ? ActorPolicy.ActionKind.TEACH_MAGICAL
                : ActorPolicy.ActionKind.TEACH_PRACTICAL);
        ActorPolicy.AuthorityVerdict auth = ActorPolicy.authorizePlayer(player, actor, authAction);
        if (!auth.allowed()) {
            return auth.messageKey() != null ? auth.messageKey() : "message.magicnpcs.teacher.busy";
        }

        // Mid-course page-turn cue at 40 ticks (§6 R07).
        if (!c.playedMidCue && (now - c.startTick) >= 40L && c.durationTicks > 40) {
            c.playedMidCue = true;
            sl.playSound(null, actor.blockPosition(), SoundEvents.BOOK_PAGE_TURN, SoundSource.NEUTRAL, 0.45F, 1.0F);
        }
        if (c.actorLease != null) {
            ctx.leases().renew(c.actorLease, now, 25L);
        }

        if (now >= c.endTick) {
            return c.kind == CourseKind.LEARN
                    ? completeLearn(ctx, sl, player, actor, lesson, c, now)
                    : completeTeach(ctx, sl, player, actor, lesson, c, now);
        }
        return null;
    }

    private static String completeLearn(ServerContext ctx, ServerLevel sl, ServerPlayer player,
                                        Mob teacher, LessonDefinition lesson, ActiveCourse c, long now) {
        FieldRecords records = FieldRecords.get(sl);
        if (records == null || records.isReadOnly()) {
            return "message.magicnpcs.unavailable";
        }
        // Re-verify library bonus didn't change mid-lesson (§8 R11).
        if (computeLearnDuration(teacher) != c.durationTicks) {
            return "message.magicnpcs.stale";
        }
        FieldRecords.PlayerRecord pr = records.getOrCreatePlayer(player.getUUID());
        boolean newlyLearned = pr.addLearned(lesson.id());
        FieldRecords.ActorRecord tr = records.getOrCreateActor(
                teacher.getUUID(), ActorPolicy.identityDomain(teacher), sl.getSeed(), now);
        tr.setTeacherCooldownUntil(now + TEACHER_COOLDOWN_TICKS);
        records.markModified();

        // §8 R12: One-time +2 hearts on first NEW magical subject learned from an MCA teacher.
        if (newlyLearned && lesson.isMagical()
                && ActorPolicy.classify(teacher) == ActorPolicy.SubjectClass.MCA_RESIDENT
                && MagicNpcsConfig.mcaSocialFeedback() && MagicNpcsConfig.mcaLessonHearts() > 0) {
            String actionKey = lesson.action().actionId();
            if (pr.canReceiveSocialHeartAward(teacher.getUUID(), actionKey, now)) {
                // Irreversible receipt BEFORE calling host (§8 R12 & §13 R08)!
                pr.markSocialHeartReceipt(teacher.getUUID(), actionKey, now);
                records.markModified();
                HostPolicyHooks.mca().ifPresent(h -> {
                    if (h.isOperational()) {
                        h.rewardLessonHearts(teacher, player, MagicNpcsConfig.mcaLessonHearts());
                    }
                });
            }
        }
        if (newlyLearned && lesson.isMagical()) {
            FieldAdvancements.award(player, FieldAdvancements.LEARN);
        }

        sl.playSound(null, teacher.blockPosition(), SoundEvents.EXPERIENCE_ORB_PICKUP, SoundSource.PLAYERS, 0.45F, 1.1F);
        spawnHandParticles(sl, teacher, 4);

        ACTIVE.remove(c.playerUuid);
        ctx.leases().release(c.actorLease);
        if (c.callback != null) {
            c.callback.onComplete(player, CourseKind.LEARN, lesson.id(), teacher.getUUID());
        }
        return null;
    }

    private static String completeStudy(ServerLevel sl, ServerPlayer player,
                                        LessonDefinition lesson, ActiveCourse c) {
        FieldRecords records = FieldRecords.get(sl);
        if (records == null || records.isReadOnly()
                || !MagicNpcsConfig.fieldIndependentStudy() || !MagicNpcsConfig.fieldMagicalLessons()) {
            return "message.magicnpcs.unavailable";
        }
        FieldRecords.PlayerRecord pr = records.getOrCreatePlayer(player.getUUID());
        if (pr.knows(lesson.id())) {
            return "message.magicnpcs.stale";
        }
        // Deduct 1 book + 1 lapis ONLY at completion (waived in creative, §6 R07).
        if (!player.isCreative()) {
            if (!hasItems(player.getInventory(), Items.BOOK, 1)
                    || !hasItems(player.getInventory(), Items.LAPIS_LAZULI, 1)) {
                return "message.magicnpcs.short.study";
            }
            consumeItems(player.getInventory(), Items.BOOK, 1);
            consumeItems(player.getInventory(), Items.LAPIS_LAZULI, 1);
        }
        pr.addLearned(lesson.id());
        records.markModified();
        FieldAdvancements.award(player, FieldAdvancements.LEARN);

        sl.playSound(null, c.stationPos, SoundEvents.EXPERIENCE_ORB_PICKUP, SoundSource.PLAYERS, 0.45F, 1.15F);
        sl.sendParticles(ParticleTypes.ENCHANT,
                c.stationPos.getX() + 0.5D, c.stationPos.getY() + 1.1D, c.stationPos.getZ() + 0.5D,
                4, 0.25D, 0.2D, 0.25D, 0.05D);

        ACTIVE.remove(c.playerUuid);
        if (c.callback != null) {
            c.callback.onComplete(player, CourseKind.STUDY, lesson.id(), null);
        }
        return null;
    }

    private static String completeTeach(ServerContext ctx, ServerLevel sl, ServerPlayer player,
                                        Mob pupil, LessonDefinition lesson, ActiveCourse c, long now) {
        FieldRecords records = FieldRecords.get(sl);
        if (records == null || records.isReadOnly()) {
            return "message.magicnpcs.unavailable";
        }
        FieldRecords.PlayerRecord pr = records.peekPlayer(player.getUUID());
        if (!lesson.starting() && (pr == null || !pr.knows(lesson.id()))) {
            return "message.magicnpcs.stale";
        }
        FieldRecords.ActorRecord ar = records.getOrCreateActor(
                pupil.getUUID(), ActorPolicy.identityDomain(pupil), sl.getSeed(), now);
        if (ar.revision() != c.expectedActorRevision) {
            return "message.magicnpcs.stale";
        }
        // Re-verify Kingdoms canonical settlement match on commit (§9 R14).
        if (c.expectedSettlementId != null) {
            HostPolicyHooks.KingdomsHook kh = HostPolicyHooks.kingdoms().orElse(null);
            if (kh != null) {
                var check = kh.checkGuardEditAuthority(player, sl, pupil.blockPosition());
                if (check.blocked() || !c.expectedSettlementId.equals(check.settlementId())) {
                    return "message.magicnpcs.teacher.authority";
                }
            }
        }
        // Deduct 1 paper ONLY at completion (waived in creative, §6 R07).
        if (!player.isCreative()) {
            if (!hasItems(player.getInventory(), Items.PAPER, 1)) {
                return "message.magicnpcs.short.paper";
            }
            consumeItems(player.getInventory(), Items.PAPER, 1);
        }

        // Atomic replace: preserves wraps & unrelated cooldowns!
        ar.equipLesson(lesson.id(), player.getUUID());
        ar.recordEdit(player.getUUID(), now, MagicNpcsConfig.fieldChangeLockTicks(), true);
        records.markModified();

        // Trigger immediate reconcile if Iron's is active so magical lesson priority engages.
        HostPolicyHooks.irons().ifPresent(h -> h.reconcileNow(pupil, ReconcileReason.MANUAL_SCHOOL));
        FieldAdvancements.award(player, FieldAdvancements.TEACH);

        sl.playSound(null, pupil.blockPosition(), SoundEvents.EXPERIENCE_ORB_PICKUP, SoundSource.PLAYERS, 0.45F, 1.1F);
        spawnHandParticles(sl, pupil, 4);

        ACTIVE.remove(c.playerUuid);
        ctx.leases().release(c.actorLease);
        if (c.callback != null) {
            c.callback.onComplete(player, CourseKind.TEACH, lesson.id(), pupil.getUUID());
        }
        return null;
    }

    // --- Inventory helpers (ordinary player inventory only, never containers) --------------------

    public static boolean hasItems(Inventory inv, Item item, int count) {
        if (count <= 0) return true;
        int found = 0;
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack st = inv.getItem(i);
            if (st.is(item)) {
                found += st.getCount();
                if (found >= count) {
                    return true;
                }
            }
        }
        return false;
    }

    public static int countItems(Inventory inv, Item item) {
        int found = 0;
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack st = inv.getItem(i);
            if (st.is(item)) {
                found += st.getCount();
            }
        }
        return found;
    }

    public static int consumeItems(Inventory inv, Item item, int count) {
        int remaining = count;
        for (int i = 0; i < inv.getContainerSize() && remaining > 0; i++) {
            ItemStack st = inv.getItem(i);
            if (st.is(item)) {
                int take = Math.min(remaining, st.getCount());
                st.shrink(take);
                remaining -= take;
            }
        }
        inv.setChanged();
        return count - remaining;
    }

    private static void spawnHandParticles(ServerLevel sl, Mob actor, int count) {
        sl.sendParticles(ParticleTypes.ENCHANT,
                actor.getX(), actor.getY() + actor.getBbHeight() * 0.65D, actor.getZ(),
                count, 0.25D, 0.15D, 0.25D, 0.05D);
    }
}
