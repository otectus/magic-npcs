package com.otectus.magicnpcs.core.training;

import com.otectus.magicnpcs.MagicNpcs;
import com.otectus.magicnpcs.core.persistence.FieldRecords;
import net.minecraft.advancements.Advancement;
import net.minecraft.advancements.AdvancementProgress;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;

import java.util.UUID;

/**
 * Server-owned advancement grants for the six field advancement nodes (§10 R15).
 *
 * <p>Uses vanilla {@code minecraft:impossible} criterion named {@code "done"} for the five
 * non-root nodes. When an advancement is absent (for example {@code field/learn} and
 * {@code field/defend} omitted without Iron's), awarding is a clean no-op.
 */
public final class FieldAdvancements {

    public static final ResourceLocation ROOT = new ResourceLocation(MagicNpcs.MODID, "field/root");
    public static final ResourceLocation SUPPLY = new ResourceLocation(MagicNpcs.MODID, "field/supply");
    public static final ResourceLocation LEARN = new ResourceLocation(MagicNpcs.MODID, "field/learn");
    public static final ResourceLocation TEACH = new ResourceLocation(MagicNpcs.MODID, "field/teach");
    public static final ResourceLocation RESCUE = new ResourceLocation(MagicNpcs.MODID, "field/rescue");
    public static final ResourceLocation DEFEND = new ResourceLocation(MagicNpcs.MODID, "field/defend");

    private static final String CRITERION = "done";
    private static final double WITNESS_RANGE_SQR = 16.0D * 16.0D;

    private FieldAdvancements() {}

    /** Grant one server-owned field advancement criterion to {@code player} if loaded on this server. */
    public static boolean award(ServerPlayer player, ResourceLocation advancementId) {
        if (player == null || advancementId == null || player.getServer() == null) {
            return false;
        }
        Advancement adv = player.getServer().getAdvancements().getAdvancement(advancementId);
        if (adv == null) {
            return false;
        }
        AdvancementProgress progress = player.getAdvancements().getOrStartProgress(adv);
        if (progress.isDone()) {
            return false;
        }
        return player.getAdvancements().award(adv, CRITERION);
    }

    /**
     * Award a witnessed helper action ({@link #RESCUE} or {@link #DEFEND}) to the helper's last
     * successful lesson trainer, verifying online presence, same dimension, &le;16 blocks, and
     * unobstructed sight (§10 R15).
     */
    public static boolean awardWitnessedToTrainer(ServerLevel level, Mob helper, ResourceLocation advancementId) {
        if (level == null || helper == null || advancementId == null) {
            return false;
        }
        MinecraftServer server = level.getServer();
        if (server == null) {
            return false;
        }
        FieldRecords records = FieldRecords.get(level);
        if (records == null) {
            return false;
        }
        FieldRecords.ActorRecord ar = records.peekActor(helper.getUUID());
        if (ar == null || ar.lessonTrainer() == null) {
            return false;
        }
        UUID trainerId = ar.lessonTrainer();
        ServerPlayer trainer = server.getPlayerList().getPlayer(trainerId);
        if (trainer == null || !trainer.isAlive() || trainer.isSpectator()
                || trainer.level() != level) {
            return false;
        }
        if (trainer.distanceToSqr(helper) > WITNESS_RANGE_SQR) {
            return false;
        }
        if (!trainer.hasLineOfSight(helper)) {
            return false;
        }
        return award(trainer, advancementId);
    }
}
