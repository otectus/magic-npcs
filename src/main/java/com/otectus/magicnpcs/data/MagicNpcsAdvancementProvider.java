package com.otectus.magicnpcs.data;

import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import com.otectus.magicnpcs.core.training.FieldAdvancements;
import com.otectus.magicnpcs.registry.MagicNpcsItems;
import net.minecraft.advancements.Advancement;
import net.minecraft.advancements.AdvancementType;
import net.minecraft.advancements.CriteriaTriggers;
import net.minecraft.advancements.critereon.ImpossibleTrigger;
import net.minecraft.advancements.critereon.InventoryChangeTrigger;
import net.minecraft.core.HolderLookup;
import net.minecraft.data.CachedOutput;
import net.minecraft.data.DataProvider;
import net.minecraft.data.PackOutput;
import net.minecraft.data.advancements.AdvancementSubProvider;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ItemLike;
import net.neoforged.neoforge.common.conditions.ICondition;
import net.neoforged.neoforge.common.conditions.ModLoadedCondition;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Generates the six visible field advancement nodes under singular
 * {@code data/magicnpcs/advancement/field/} (§10 R15).
 *
 * <p>{@code field/learn} and {@code field/defend} carry {@code neoforge:conditions} with
 * {@code neoforge:mod_loaded("irons_spellbooks")} so they are cleanly omitted when Iron's
 * Spellbooks is absent.
 */
public final class MagicNpcsAdvancementProvider implements DataProvider {

    private static final ResourceLocation BOOKSHELF_BG =
            ResourceLocation.fromNamespaceAndPath("minecraft", "textures/block/bookshelf.png");

    private final PackOutput.PathProvider path;
    private final CompletableFuture<HolderLookup.Provider> registries;

    public MagicNpcsAdvancementProvider(PackOutput output, CompletableFuture<HolderLookup.Provider> registries) {
        this.path = output.createPathProvider(PackOutput.Target.DATA_PACK, "advancement");
        this.registries = registries;
    }

    @Override
    public CompletableFuture<?> run(CachedOutput cache) {
        return registries.thenCompose(lookup -> {
            List<CompletableFuture<?>> futures = new ArrayList<>();

            // 1. field/root — obtain School Tome
            Advancement.Builder root = Advancement.Builder.advancement()
                    .display(MagicNpcsItems.SCHOOL_TOME.get(),
                            Component.translatable("advancement.magicnpcs.field.root.title"),
                            Component.translatable("advancement.magicnpcs.field.root.desc"),
                            BOOKSHELF_BG, AdvancementType.TASK, true, true, false)
                    .addCriterion("has_tome",
                            InventoryChangeTrigger.TriggerInstance.hasItems(MagicNpcsItems.SCHOOL_TOME.get()));
            futures.add(savePlain(cache, lookup, FieldAdvancements.ROOT, root));

            // 2. field/supply — give wraps to a helper (parent: root)
            futures.add(savePlain(cache, lookup, FieldAdvancements.SUPPLY,
                    childNode(FieldAdvancements.ROOT, MagicNpcsItems.FIELD_WRAP.get(), "supply", AdvancementType.TASK)));

            // 3. field/learn — learn a new magical lesson (parent: root, conditional on irons_spellbooks!)
            futures.add(saveIronsConditional(cache, lookup, FieldAdvancements.LEARN,
                    childNode(FieldAdvancements.ROOT, Items.BOOK, "learn", AdvancementType.TASK)));

            // 4. field/teach — equip any lesson on a helper (parent: root)
            futures.add(savePlain(cache, lookup, FieldAdvancements.TEACH,
                    childNode(FieldAdvancements.ROOT, Items.PAPER, "teach", AdvancementType.TASK)));

            // 5. field/rescue — witness trained helper rescue within 16 blocks (parent: teach)
            futures.add(savePlain(cache, lookup, FieldAdvancements.RESCUE,
                    childNode(FieldAdvancements.TEACH, Items.GOLDEN_APPLE, "rescue", AdvancementType.GOAL)));

            // 6. field/defend — witness trained defender tactical shot within 16 blocks (parent: teach, conditional on Iron's!)
            futures.add(saveIronsConditional(cache, lookup, FieldAdvancements.DEFEND,
                    childNode(FieldAdvancements.TEACH, Items.ARROW, "defend", AdvancementType.GOAL)));

            return CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new));
        });
    }

    private static Advancement.Builder childNode(ResourceLocation parentId, ItemLike icon,
                                                 String keySuffix, AdvancementType frame) {
        return Advancement.Builder.advancement()
                .parent(AdvancementSubProvider.createPlaceholder(parentId.toString()))
                .display(icon,
                        Component.translatable("advancement.magicnpcs.field." + keySuffix + ".title"),
                        Component.translatable("advancement.magicnpcs.field." + keySuffix + ".desc"),
                        null, frame, true, true, false)
                .addCriterion("done", CriteriaTriggers.IMPOSSIBLE.createCriterion(new ImpossibleTrigger.TriggerInstance()));
    }

    private CompletableFuture<?> savePlain(CachedOutput cache, HolderLookup.Provider lookup,
                                           ResourceLocation id, Advancement.Builder builder) {
        Advancement adv = builder.build(id).value();
        JsonObject json = Advancement.CODEC.encodeStart(
                lookup.createSerializationContext(JsonOps.INSTANCE), adv).getOrThrow().getAsJsonObject();
        return DataProvider.saveStable(cache, json, path.json(id));
    }

    private CompletableFuture<?> saveIronsConditional(CachedOutput cache, HolderLookup.Provider lookup,
                                                      ResourceLocation id, Advancement.Builder builder) {
        Advancement adv = builder.build(id).value();
        JsonObject json = Advancement.CODEC.encodeStart(
                lookup.createSerializationContext(JsonOps.INSTANCE), adv).getOrThrow().getAsJsonObject();
        ICondition.writeConditions(lookup, json, new ModLoadedCondition("irons_spellbooks"));
        return DataProvider.saveStable(cache, json, path.json(id));
    }

    @Override
    public String getName() {
        return "Magic NPCs field advancements";
    }
}
