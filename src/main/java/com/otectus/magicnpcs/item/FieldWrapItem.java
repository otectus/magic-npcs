package com.otectus.magicnpcs.item;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;

import java.util.List;

/**
 * Field wrap — consumable field-care supply handed to trained helpers through the School Tome
 * (R07, R15). Server validates exact item ID; never a withdrawable inventory.
 */
public class FieldWrapItem extends Item {

    public FieldWrapItem(Properties properties) {
        super(properties);
    }

    @Override
    public void appendHoverText(ItemStack stack, Level level, List<Component> tooltip, TooltipFlag flag) {
        tooltip.add(Component.translatable("item.magicnpcs.field_wrap.desc").withStyle(ChatFormatting.GRAY));
    }
}
