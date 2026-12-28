package com.otectus.magicnpcs.command;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.otectus.magicnpcs.config.MagicNpcsConfig;
import com.otectus.magicnpcs.core.assignment.ActorPolicy;
import com.otectus.magicnpcs.core.training.KingdomsCommissionService;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.Collection;
import java.util.List;

/**
 * {@code /magicnpcs commission <school>} (survival look-target) and
 * {@code /magicnpcs commission <targets> <school>} (UUID or operator selector) — optional
 * MCA: Kingdoms settlement mage commissioning (1.0.0 Phase D). Accessible to survival players
 * (permission 0) via crosshair targeting without needing operator entity selectors.
 */
public final class CommissionCommand {

    private CommissionCommand() {}

    public static LiteralArgumentBuilder<CommandSourceStack> node() {
        LiteralArgumentBuilder<CommandSourceStack> node = Commands.literal("commission")
                .requires(src -> src.hasPermission(0));
        Usage.on(node, "/magicnpcs commission needs a school (look at the guard/recruit within 5 blocks):",
                List.of(
                        new Usage.Line("/magicnpcs commission <school>",
                                "commission the settlement guard or owned recruit you are looking at"),
                        new Usage.Line("/magicnpcs commission <targets> <school>",
                                "commission targeted guard(s) or recruit(s) by UUID or operator selector")));
        node.then(Commands.argument("school", ResourceLocationArgument.id())
                .suggests((ctx, b) -> SharedSuggestionProvider.suggest(
                        MagicNpcsConfig.kingdomsAllowedMageSchools().stream()
                                .map(ResourceLocation::toString), b))
                .executes(CommissionCommand::executeLookTarget));
        node.then(Commands.argument("targets", EntityArgument.entities())
                .then(Commands.argument("school", ResourceLocationArgument.id())
                        .suggests((ctx, b) -> SharedSuggestionProvider.suggest(
                                MagicNpcsConfig.kingdomsAllowedMageSchools().stream()
                                        .map(ResourceLocation::toString), b))
                        .executes(CommissionCommand::executeTargets)));
        return node;
    }

    private static int executeLookTarget(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack src = ctx.getSource();
        ServerPlayer player;
        try {
            player = src.getPlayerOrException();
        } catch (CommandSyntaxException e) {
            src.sendFailure(Component.literal("Only a live player with settlement authority can commission mages."));
            return 0;
        }
        Mob target = findLookTarget(player);
        if (target == null) {
            src.sendFailure(Component.translatable("message.magicnpcs.commission.no_target"));
            return 0;
        }
        ResourceLocation school = KingdomsCommissionService.normalizeSchoolId(
                ResourceLocationArgument.getId(ctx, "school"),
                MagicNpcsConfig.kingdomsAllowedMageSchools());
        return runCommission(src, player, List.of(target), school);
    }

    private static int executeTargets(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        CommandSourceStack src = ctx.getSource();
        ServerPlayer player;
        try {
            player = src.getPlayerOrException();
        } catch (CommandSyntaxException e) {
            src.sendFailure(Component.literal("Only a live player with settlement authority can commission mages."));
            return 0;
        }
        ResourceLocation school = KingdomsCommissionService.normalizeSchoolId(
                ResourceLocationArgument.getId(ctx, "school"),
                MagicNpcsConfig.kingdomsAllowedMageSchools());
        return runCommission(src, player, EntityArgument.getEntities(ctx, "targets"), school);
    }

    private static int runCommission(CommandSourceStack src, ServerPlayer player,
                                     Collection<? extends Entity> entities, ResourceLocation school) {
        if (school == null) {
            src.sendFailure(Component.literal("Invalid school id."));
            return 0;
        }
        ServerLevel level = player.serverLevel();
        int succeeded = 0;
        int attempted = 0;
        for (Entity e : entities) {
            if (!(e instanceof Mob mob)) {
                continue;
            }
            attempted++;
            KingdomsCommissionService.Outcome out = KingdomsCommissionService.commission(player, level, mob, school);
            Object[] args = out.args().toArray(new Object[0]);
            if (out.ok()) {
                succeeded++;
                src.sendSuccess(() -> Component.translatable(out.messageKey(), args)
                        .withStyle(ChatFormatting.GREEN), false);
            } else {
                src.sendSuccess(() -> Component.literal(mob.getName().getString() + ": ")
                        .withStyle(ChatFormatting.YELLOW)
                        .append(Component.translatable(out.messageKey(), args).withStyle(ChatFormatting.YELLOW)), false);
            }
        }
        if (attempted == 0) {
            src.sendFailure(Component.literal("No mobs selected."));
        }
        return succeeded;
    }

    private static Mob findLookTarget(ServerPlayer player) {
        double range = ActorPolicy.MAX_INTERACT_RANGE;
        Vec3 eye = player.getEyePosition();
        Vec3 look = player.getViewVector(1.0F);
        Vec3 end = eye.add(look.scale(range));
        AABB box = player.getBoundingBox().expandTowards(look.scale(range)).inflate(1.0D);
        EntityHitResult hit = ProjectileUtil.getEntityHitResult(
                player, eye, end, box,
                e -> e instanceof Mob m && m.isAlive() && !m.isSpectator(),
                range * range);
        return (hit != null && hit.getEntity() instanceof Mob mob) ? mob : null;
    }
}
