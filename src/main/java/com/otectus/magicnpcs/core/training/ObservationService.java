package com.otectus.magicnpcs.core.training;

import com.otectus.magicnpcs.config.MagicNpcsConfig;
import com.otectus.magicnpcs.core.caster.CastIntent;
import com.otectus.magicnpcs.core.persistence.FieldRecords;
import com.otectus.magicnpcs.core.runtime.ServerContext;
import com.otectus.magicnpcs.registry.MagicNpcsItems;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.Level;

import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Tracks active player Watch sessions (§6 R07 Learn by watching) and receives genuine AI cast
 * lifecycle events to unlock observed lessons, mark magical lesson demonstrations, award witnessed
 * advancements, and trigger MCA neighbor rescue mood on verified ally heals.
 *
 * <p>Vanilla-only; hooked into {@code CastCoordinator} from {@code IronsIntegration} only when
 * Iron's Spellbooks is loaded.
 */
public final class ObservationService {

    private static final double WATCH_RANGE_SQR = 16.0D * 16.0D;

    private record ObservedAttempt(ResourceLocation canonicalSpell, CastIntent intent) {}

    private static final class WatchSession {
        final UUID playerUuid;
        final UUID actorUuid;
        final ResourceKey<Level> dimension;
        final long expiresAtTick;
        final Map<Long, ObservedAttempt> acceptedAttempts = new HashMap<>(4);

        WatchSession(UUID playerUuid, UUID actorUuid, ResourceKey<Level> dimension, long expiresAtTick) {
            this.playerUuid = playerUuid;
            this.actorUuid = actorUuid;
            this.dimension = dimension;
            this.expiresAtTick = expiresAtTick;
        }
    }

    private static final Map<UUID, WatchSession> ACTIVE_WATCHES = new HashMap<>();

    private ObservationService() {}

    public static void clearAll() {
        ACTIVE_WATCHES.clear();
    }

    public static int activeWatchCount() {
        return ACTIVE_WATCHES.size();
    }

    public static UUID watchingActorOf(UUID playerUuid) {
        WatchSession s = ACTIVE_WATCHES.get(playerUuid);
        return s == null ? null : s.actorUuid;
    }

    public static long watchTicksRemaining(UUID playerUuid, long now) {
        WatchSession s = ACTIVE_WATCHES.get(playerUuid);
        return s == null ? 0L : Math.max(0L, s.expiresAtTick - now);
    }

    /** Start or replace a player's single live Watch session (§6 R07). Persists after Tome close. */
    public static boolean startWatch(ServerPlayer player, Mob actor) {
        if (player == null || actor == null || !(actor.level() instanceof ServerLevel sl)
                || player.level() != sl || !actor.isAlive() || actor.isRemoved()) {
            return false;
        }
        if (!MagicNpcsConfig.fieldEnabled() || !MagicNpcsConfig.fieldMagicalLessons()) {
            return false;
        }
        if (!holdsTomeInMainHand(player)) {
            return false;
        }
        ServerContext ctx = ServerContext.current();
        long now = ctx != null ? ctx.overworldGameTime() : sl.getGameTime();
        long expires = now + MagicNpcsConfig.fieldObserveTicks();
        ACTIVE_WATCHES.put(player.getUUID(), new WatchSession(player.getUUID(), actor.getUUID(), sl.dimension(), expires));
        return true;
    }

    public static void cancelWatch(UUID playerUuid) {
        if (playerUuid != null) {
            ACTIVE_WATCHES.remove(playerUuid);
        }
    }

    /** End watches whose expiry, dimension, target presence, player life, or main-hand Tome broke. */
    public static void tick(ServerContext ctx) {
        if (ctx == null || ACTIVE_WATCHES.isEmpty()) {
            return;
        }
        MinecraftServer server = ctx.server();
        long now = ctx.overworldGameTime();
        Iterator<Map.Entry<UUID, WatchSession>> it = ACTIVE_WATCHES.entrySet().iterator();
        while (it.hasNext()) {
            WatchSession ws = it.next().getValue();
            ServerPlayer player = server.getPlayerList().getPlayer(ws.playerUuid);
            if (player == null || !player.isAlive() || player.isSpectator()
                    || !player.level().dimension().equals(ws.dimension)
                    || !holdsTomeInMainHand(player)) {
                it.remove();
                continue;
            }
            ServerLevel sl = server.getLevel(ws.dimension);
            Entity target = sl == null ? null : sl.getEntity(ws.actorUuid);
            if (!(target instanceof Mob mob) || !mob.isAlive() || mob.isRemoved()) {
                it.remove();
                continue;
            }
            if (now >= ws.expiresAtTick) {
                player.displayClientMessage(Component.translatable("message.magicnpcs.watch.expired"), true);
                it.remove();
            }
        }
    }

    /**
     * Record a genuine AI cast acceptance for all valid observers within 16 blocks with main-hand
     * Tome and unobstructed sight (§6 R07). Detached/script/audit casts MUST NOT call this.
     */
    public static void onAiCastAccepted(Mob caster, ResourceLocation canonicalSpell, CastIntent intent,
                                        long attemptSequence) {
        if (caster == null || canonicalSpell == null || intent == null
                || !(caster.level() instanceof ServerLevel sl) || ACTIVE_WATCHES.isEmpty()) {
            return;
        }
        MinecraftServer server = sl.getServer();
        UUID casterId = caster.getUUID();
        for (WatchSession ws : ACTIVE_WATCHES.values()) {
            if (!casterId.equals(ws.actorUuid) || !sl.dimension().equals(ws.dimension)) {
                continue;
            }
            ServerPlayer player = server.getPlayerList().getPlayer(ws.playerUuid);
            if (isValidObserver(player, caster)) {
                if (ws.acceptedAttempts.size() > 16) {
                    ws.acceptedAttempts.clear();
                }
                ws.acceptedAttempts.put(attemptSequence, new ObservedAttempt(canonicalSpell, intent));
            }
        }
    }

    /**
     * Handle genuine AI cast completion: unlock observed lessons, mark magical lesson demonstrated,
     * grant witnessed defend/rescue advancements, and award MCA neighbor rescue mood on verified
     * ally healing delta (§6 R07, §8 R12, §10 R15).
     */
    public static void onAiCastCompleted(Mob caster, ResourceLocation canonicalSpell, CastIntent intent,
                                         LivingEntity recipient, long attemptSequence,
                                         String lessonActionKey, float recipientHealthBefore) {
        if (caster == null || canonicalSpell == null || !(caster.level() instanceof ServerLevel sl)) {
            return;
        }
        MinecraftServer server = sl.getServer();
        FieldRecords records = FieldRecords.get(sl);
        long now = ServerContext.current() != null ? ServerContext.current().overworldGameTime() : sl.getGameTime();

        // 1. Unlock observed lesson for every valid observer whose acceptance matched attemptSequence.
        LessonAction matchedAction = LessonAction.forObservedCast(canonicalSpell, intent);
        if (matchedAction != null && records != null && !records.isReadOnly()
                && MagicNpcsConfig.fieldEnabled() && MagicNpcsConfig.fieldMagicalLessons()) {
            List<LessonDefinition> variants = TrainingCatalog.current().lessonsForAction(matchedAction);
            UUID casterId = caster.getUUID();
            for (WatchSession ws : ACTIVE_WATCHES.values()) {
                if (!casterId.equals(ws.actorUuid) || !sl.dimension().equals(ws.dimension)) {
                    continue;
                }
                ObservedAttempt accepted = ws.acceptedAttempts.remove(attemptSequence);
                if (accepted == null || !canonicalSpell.equals(accepted.canonicalSpell())
                        || intent != accepted.intent()) {
                    continue;
                }
                ServerPlayer player = server.getPlayerList().getPlayer(ws.playerUuid);
                if (!isValidObserver(player, caster)) {
                    continue;
                }
                FieldRecords.PlayerRecord pr = records.getOrCreatePlayer(player.getUUID());
                // Built-in ID first, then lowest enabled ID on later distinct casts (§6 R07).
                for (LessonDefinition def : variants) {
                    if (!pr.knows(def.id())) {
                        pr.addLearned(def.id());
                        records.markModified();
                        FieldAdvancements.award(player, FieldAdvancements.LEARN);
                        sl.playSound(null, player.blockPosition(), SoundEvents.EXPERIENCE_ORB_PICKUP,
                                SoundSource.PLAYERS, 0.45F, 1.15F);
                        player.displayClientMessage(
                                Component.translatable("message.magicnpcs.watch.learned",
                                        Component.translatable(def.titleKey())), true);
                        break;
                    }
                }
            }
        }

        // 2. Helper lesson demonstration + witnessed defend advancement (§6 R07, §10 R15).
        if (lessonActionKey != null && records != null && !records.isReadOnly()) {
            FieldRecords.ActorRecord ar = records.peekActor(caster.getUUID());
            if (ar != null && ar.equippedLesson() != null) {
                LessonDefinition eq = TrainingCatalog.current().lesson(ar.equippedLesson());
                if (eq != null && eq.action().actionId().equals(lessonActionKey)) {
                    ar.markDemonstrated();
                    records.markModified();
                    if (eq.action().isOffensiveShot()) {
                        FieldAdvancements.awardWitnessedToTrainer(sl, caster, FieldAdvancements.DEFEND);
                    }
                }
            }
        }

        // 3. Verified ally healing delta -> witnessed rescue advancement + MCA neighbor rescue mood (§8 R12).
        if (intent == CastIntent.ALLY && recipient != null && recipient.isAlive()
                && recipient.getHealth() > recipientHealthBefore + 1e-4F) {
            FieldAdvancements.awardWitnessedToTrainer(sl, caster, FieldAdvancements.RESCUE);
            if (records != null && !records.isReadOnly()) {
                FieldRecords.ActorRecord ar = records.peekActor(caster.getUUID());
                boolean belowHalfBefore = recipientHealthBefore < recipient.getMaxHealth() * 0.5F;
                FieldCareService.maybeAwardNeighborRescueMood(sl, records, caster, recipient, ar,
                        belowHalfBefore, now);
            }
        }
    }

    public static void onAiCastCancelled(Mob caster, long attemptSequence) {
        if (caster == null || ACTIVE_WATCHES.isEmpty()) {
            return;
        }
        UUID casterId = caster.getUUID();
        for (WatchSession ws : ACTIVE_WATCHES.values()) {
            if (casterId.equals(ws.actorUuid)) {
                ws.acceptedAttempts.remove(attemptSequence);
            }
        }
    }

    private static boolean isValidObserver(ServerPlayer player, Mob caster) {
        if (player == null || !player.isAlive() || player.isSpectator()
                || player.level() != caster.level() || !holdsTomeInMainHand(player)) {
            return false;
        }
        return player.distanceToSqr(caster) <= WATCH_RANGE_SQR && player.hasLineOfSight(caster);
    }

    private static boolean holdsTomeInMainHand(ServerPlayer player) {
        return player.getItemInHand(InteractionHand.MAIN_HAND).is(MagicNpcsItems.SCHOOL_TOME.get());
    }
}
