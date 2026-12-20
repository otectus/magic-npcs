package com.otectus.magicnpcs.command;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.otectus.magicnpcs.compat.BridgeStatus;
import com.otectus.magicnpcs.config.MagicNpcsConfig;
import com.otectus.magicnpcs.core.SchoolData;
import com.otectus.magicnpcs.core.assignment.ActorPolicy;
import com.otectus.magicnpcs.core.persistence.FieldRecords;
import com.otectus.magicnpcs.core.runtime.ServerContext;
import com.otectus.magicnpcs.core.training.FieldCareService;
import com.otectus.magicnpcs.core.training.InstructionService;
import com.otectus.magicnpcs.core.training.ObservationService;
import com.otectus.magicnpcs.core.training.TomeService;
import com.otectus.magicnpcs.core.training.TrainingCatalog;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;

import java.util.Collection;

/**
 * Unconditional Iron's-free {@code /magicnpcs training} command tree (§12 R16):
 * <ul>
 *   <li>{@code /magicnpcs training inspect <targets>}</li>
 *   <li>{@code /magicnpcs training validate}</li>
 *   <li>{@code /magicnpcs training stats}</li>
 *   <li>{@code /magicnpcs training unlock <target>} (releases edit lock only)</li>
 * </ul>
 * Uses {@code schools.control.commandPermissionLevel}.
 */
public final class TrainingCommand {

    private TrainingCommand() {}

    public static LiteralArgumentBuilder<CommandSourceStack> node() {
        return Commands.literal("training")
                .requires(src -> src.hasPermission(MagicNpcsConfig.schoolCommandPermissionLevel()))
                .executes(ctx -> {
                    ctx.getSource().sendSuccess(() -> Component.literal(
                            "Usage: /magicnpcs training <inspect <targets>|validate|stats|unlock <target>>")
                            .withStyle(ChatFormatting.YELLOW), false);
                    return 1;
                })
                .then(Commands.literal("inspect")
                        .then(Commands.argument("targets", EntityArgument.entities())
                                .executes(ctx -> inspect(ctx.getSource(), EntityArgument.getEntities(ctx, "targets")))))
                .then(Commands.literal("validate")
                        .executes(ctx -> validate(ctx.getSource())))
                .then(Commands.literal("stats")
                        .executes(ctx -> stats(ctx.getSource())))
                .then(Commands.literal("unlock")
                        .then(Commands.argument("target", EntityArgument.entity())
                                .executes(ctx -> unlock(ctx.getSource(), EntityArgument.getEntity(ctx, "target")))));
    }

    private static int inspect(CommandSourceStack src, Collection<? extends Entity> targets) {
        int shown = 0;
        ServerLevel sl = src.getLevel();
        FieldRecords records = FieldRecords.get(sl);
        ServerContext ctx = ServerContext.current();
        long now = ctx != null ? ctx.overworldGameTime() : sl.getGameTime();

        for (Entity entity : targets) {
            if (!(entity instanceof Mob mob)) {
                continue;
            }
            shown++;
            ActorPolicy.SubjectClass cls = ActorPolicy.classify(mob);
            ActorPolicy.EligibilityVerdict elig = ActorPolicy.checkEligibility(mob, false);
            FieldRecords.ActorRecord ar = records == null ? null : records.peekActor(mob.getUUID());
            FieldRecords.EconomyRecord econ = records == null ? null : records.peekEconomy(mob.getUUID());

            src.sendSuccess(() -> Component.literal("=== " + mob.getName().getString() + " (" + mob.getUUID() + ") ===")
                    .withStyle(ChatFormatting.GOLD), false);
            src.sendSuccess(() -> Component.literal("  Class: " + cls + " | Domain: " + ActorPolicy.identityDomain(mob)
                    + " | Eligible: " + elig.allowed() + (elig.detail() == null ? "" : " (" + elig.detail() + ")"))
                    .withStyle(ChatFormatting.GRAY), false);
            src.sendSuccess(() -> Component.literal("  School mode: " + SchoolData.mode(mob)
                    + " | School: " + SchoolData.getSchool(mob)
                    + " | Busy: " + (ctx != null && ctx.leases().isBusy(mob.getUUID(), now)))
                    .withStyle(ChatFormatting.AQUA), false);
            if (ar != null) {
                long lockRem = ar.lockRemaining(now);
                src.sendSuccess(() -> Component.literal("  Lesson: " + ar.equippedLesson()
                        + " (demonstrated=" + ar.demonstrated() + ")"
                        + " | Wraps: " + ar.wrapUses() + "/" + MagicNpcsConfig.fieldSupplyLimit()
                        + " | Lock: " + lockRem + "t | Rev: " + ar.revision())
                        .withStyle(ChatFormatting.GREEN), false);
            } else {
                src.sendSuccess(() -> Component.literal("  Training record: none (unmodified)")
                        .withStyle(ChatFormatting.DARK_GRAY), false);
            }
            if (econ != null) {
                src.sendSuccess(() -> Component.literal("  Economy: init=" + econ.initialized()
                        + " manaSnap=" + String.format("%.1f", econ.lastManagedMana())
                        + " spellCDs=" + econ.spellDeadlinesSnapshot().size()
                        + " guardRec=" + econ.guardRecoveryRemaining(now) + "t"
                        + " recCareCD=" + econ.recipientCareRemaining(now) + "t")
                        .withStyle(ChatFormatting.YELLOW), false);
            }
        }
        if (shown == 0) {
            src.sendFailure(Component.literal("No living Mob entities matched selector."));
        }
        return shown;
    }

    private static int validate(CommandSourceStack src) {
        TrainingCatalog catalog = TrainingCatalog.current();
        src.sendSuccess(() -> Component.literal("Magic NPCs Training Catalog (epoch " + catalog.epoch() + "): "
                + catalog.enabledLessons().size() + "/" + catalog.allLessons().size() + " lessons, "
                + catalog.winningRoleByProfession().size() + " active profession roles, "
                + catalog.problems().size() + " problem(s).")
                .withStyle(catalog.problems().isEmpty() ? ChatFormatting.GREEN : ChatFormatting.YELLOW), false);
        for (TrainingCatalog.CatalogProblem p : catalog.problems()) {
            src.sendSuccess(() -> Component.literal("  - " + p.describe()).withStyle(ChatFormatting.RED), false);
        }
        return catalog.problems().isEmpty() ? 1 : 0;
    }

    private static int stats(CommandSourceStack src) {
        ServerContext ctx = ServerContext.current();
        FieldRecords records = FieldRecords.get(src.getServer());
        TrainingCatalog cat = TrainingCatalog.current();

        src.sendSuccess(() -> Component.literal("=== Magic NPCs Runtime & Training Stats ===")
                .withStyle(ChatFormatting.GOLD), false);
        if (ctx != null) {
            src.sendSuccess(() -> Component.literal("  Indexed mobs: " + ctx.indexedMobCount()
                    + " | Pending queue: " + ctx.pendingCount()
                    + " (max age " + ctx.maxQueueAgeTicks() + "t)"
                    + " | Reconciled: " + ctx.totalReconciled()
                    + " | Discovery checks: " + ctx.totalDiscoveryChecks())
                    .withStyle(ChatFormatting.AQUA), false);
            src.sendSuccess(() -> Component.literal("  Active leases: " + ctx.leases().activeLeaseCount()
                    + " | Claims: " + ctx.leases().activeClaimCount()
                    + " | Aid scan saturations: " + ctx.aidScanSaturations())
                    .withStyle(ChatFormatting.AQUA), false);
        }
        src.sendSuccess(() -> Component.literal("  Open Tomes: " + TomeService.openSessionCount()
                + " | Active courses: " + InstructionService.activeCourseCount()
                + " | Watches: " + ObservationService.activeWatchCount()
                + " | Pending field care: " + FieldCareService.pendingCount())
                .withStyle(ChatFormatting.GREEN), false);
        if (records != null) {
            src.sendSuccess(() -> Component.literal("  Datastore (schema " + records.loadedSchema()
                    + (records.isReadOnly() ? " READ-ONLY" : "") + "): players=" + records.playerCount()
                    + " actors=" + records.actorCount()
                    + " economies=" + records.economyCount()
                    + " quarantined=" + records.quarantinedCount())
                    .withStyle(ChatFormatting.YELLOW), false);
        }
        src.sendSuccess(() -> Component.literal("  Catalog epoch: " + cat.epoch()
                + " | Lessons: " + cat.enabledLessons().size()
                + " | Roles: " + cat.winningRoleByProfession().size())
                .withStyle(ChatFormatting.GRAY), false);
        for (BridgeStatus b : BridgeStatus.all().values()) {
            src.sendSuccess(() -> Component.literal("  Bridge [" + b.modId() + "]: " + b.describe())
                    .withStyle(b.isOperational() ? ChatFormatting.GREEN : ChatFormatting.GRAY), false);
        }
        return 1;
    }

    private static int unlock(CommandSourceStack src, Entity target) {
        if (!(target instanceof Mob mob)) {
            src.sendFailure(Component.literal("Target must be a Mob."));
            return 0;
        }
        FieldRecords records = FieldRecords.get(src.getLevel());
        if (records == null || records.isReadOnly()) {
            src.sendFailure(Component.literal("Training datastore is unavailable or read-only."));
            return 0;
        }
        FieldRecords.ActorRecord ar = records.peekActor(mob.getUUID());
        if (ar == null) {
            src.sendSuccess(() -> Component.literal("No edit lock present on " + mob.getName().getString() + ".")
                    .withStyle(ChatFormatting.GRAY), false);
            return 1;
        }
        ar.clearChangeLock();
        records.markModified();
        src.sendSuccess(() -> Component.literal("Cleared training edit lock on " + mob.getName().getString() + ".")
                .withStyle(ChatFormatting.GREEN), true);
        return 1;
    }
}
