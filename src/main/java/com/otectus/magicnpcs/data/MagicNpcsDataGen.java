package com.otectus.magicnpcs.data;

import com.otectus.magicnpcs.MagicNpcs;
import net.minecraft.core.HolderLookup;
import net.minecraft.data.PackOutput;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.data.event.GatherDataEvent;

import java.util.concurrent.CompletableFuture;

/**
 * Data-generation entry point (NeoForge {@link GatherDataEvent}). Vanilla-only — no Iron's references —
 * so generation succeeds with or without Iron's on the classpath.
 */
@EventBusSubscriber(modid = MagicNpcs.MODID)
public final class MagicNpcsDataGen {
    private MagicNpcsDataGen() {}

    @SubscribeEvent
    public static void gatherData(GatherDataEvent event) {
        PackOutput output = event.getGenerator().getPackOutput();
        CompletableFuture<HolderLookup.Provider> lookup = event.getLookupProvider();
        event.getGenerator().addProvider(event.includeServer(), new SpellcasterLoadoutProvider(output));
        event.getGenerator().addProvider(event.includeServer(), new TrainingProvider(output));
        event.getGenerator().addProvider(event.includeServer(), new SchoolTomeRecipeProvider(output, lookup));
        event.getGenerator().addProvider(event.includeServer(), new MagicNpcsAdvancementProvider(output, lookup));
        event.getGenerator().addProvider(event.includeServer(),
                new MagicNpcsItemTagsProvider(output, lookup, event.getExistingFileHelper()));
    }
}
