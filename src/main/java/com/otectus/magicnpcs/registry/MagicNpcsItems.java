package com.otectus.magicnpcs.registry;

import com.otectus.magicnpcs.MagicNpcs;
import com.otectus.magicnpcs.item.FieldWrapItem;
import com.otectus.magicnpcs.item.SchoolTomeItem;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Rarity;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * Unconditional vanilla-only item registry ({@code magicnpcs:school_tome} and
 * {@code magicnpcs:field_wrap}), both placed in Tools &amp; Utilities (R06, R15).
 */
public final class MagicNpcsItems {
    public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(MagicNpcs.MODID);

    public static final DeferredItem<Item> SCHOOL_TOME = ITEMS.register("school_tome",
            () -> new SchoolTomeItem(new Item.Properties().stacksTo(1).rarity(Rarity.UNCOMMON)));

    public static final DeferredItem<Item> FIELD_WRAP = ITEMS.register("field_wrap",
            () -> new FieldWrapItem(new Item.Properties().stacksTo(64)));

    private MagicNpcsItems() {}

    public static void init(IEventBus modEventBus) {
        ITEMS.register(modEventBus);
        modEventBus.addListener(MagicNpcsItems::addToTabs);
    }

    private static void addToTabs(BuildCreativeModeTabContentsEvent event) {
        if (event.getTabKey() == CreativeModeTabs.TOOLS_AND_UTILITIES) {
            event.accept(SCHOOL_TOME);
            event.accept(FIELD_WRAP);
        }
    }
}
