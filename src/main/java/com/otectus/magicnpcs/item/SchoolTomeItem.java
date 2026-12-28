package com.otectus.magicnpcs.item;

import com.otectus.magicnpcs.config.MagicNpcsConfig;
import com.otectus.magicnpcs.core.training.TomeService;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;

import java.util.List;

/**
 * School Tome — main-hand use in the air opens <b>Field notes</b>; main-hand use on an NPC opens
 * <b>Inspect</b>; sneak-use on an NPC opens <b>Teach</b> directly with the next valid school
 * previewed without mutating anything until confirmed (R06).
 *
 * <p>Entity interactions are handled in the neutral {@link TomeService} via Forge's
 * {@code EntityInteract} and {@code EntityInteractSpecific} events so villagers, MCA residents,
 * and recruits cannot consume the click with trades, gifts, or follow toggles first.
 */
public class SchoolTomeItem extends Item {

    public SchoolTomeItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        // §5 R06: offhand Tome or disabled Tome passes through untouched.
        if (hand != InteractionHand.MAIN_HAND || !MagicNpcsConfig.SCHOOLS_ITEM_ENABLED.get()) {
            return InteractionResultHolder.pass(stack);
        }
        if (!level.isClientSide() && player instanceof ServerPlayer sp) {
            TomeService.openFieldNotes(sp, hand);
        }
        return InteractionResultHolder.sidedSuccess(stack, level.isClientSide());
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> tooltip, TooltipFlag flag) {
        tooltip.add(Component.translatable("item.magicnpcs.school_tome.desc").withStyle(ChatFormatting.GRAY));
    }
}
