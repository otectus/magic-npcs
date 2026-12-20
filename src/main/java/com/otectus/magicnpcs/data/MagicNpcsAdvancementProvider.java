package com.otectus.magicnpcs.data;

import com.google.gson.JsonObject;
import com.otectus.magicnpcs.MagicNpcs;
import com.otectus.magicnpcs.core.training.FieldAdvancements;
import com.otectus.magicnpcs.registry.MagicNpcsItems;
import net.minecraft.advancements.Advancement;
import net.minecraft.advancements.FrameType;
import net.minecraft.advancements.critereon.ImpossibleTrigger;
import net.minecraft.advancements.critereon.InventoryChangeTrigger;
import net.minecraft.data.CachedOutput;
import net.minecraft.data.DataProvider;
import net.minecraft.data.PackOutput;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ItemLike;
import net.minecraftforge.common.crafting.ConditionalAdvancement;
import net.minecraftforge.common.crafting.conditions.ModLoadedCondition;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Generates the six visible field advancement nodes under {@code data/magicnpcs/advancements/field/}
 * (§10 R15).
 *
 * <p>{@code field/learn} and {@code field/defend} are wrapped in Forge {@link ConditionalAdvancement}
 * with {@code forge:mod_loaded("irons_spellbooks")} so they are cleanly omitted from the advancement
 * tree when Iron's Spellbooks is absent.
 */
public final class MagicNpcsAdvancementProvider implements DataProvider {

    private static final ResourceLocation BOOKSHELF_BG = new ResourceLocation("minecraft", "textures/block/bookshelf.png");

    private final PackOutput.PathProvider path;

    public MagicNpcsAdvancementProvider(PackOutput output) {
        this.path = output.createPathProvider(PackOutput.Target.DATA_PACK, "advancements");
    }

    @Override
    public CompletableFuture<?> run(CachedOutput cache) {
        List<CompletableFuture<?>> futures = new ArrayList<>();

        // 1. field/root — obtain School Tome (vanilla inventory criterion, bookshelf background)
        Advancement.Builder root = Advancement.Builder.advancement()
                .display(MagicNpcsItems.SCHOOL_TOME.get(),
                        Component.translatable("advancement.magicnpcs.field.root.title"),
                        Component.translatable("advancement.magicnpcs.field.root.desc"),
                        BOOKSHELF_BG, FrameType.TASK, true, true, false)
                .addCriterion("has_tome", InventoryChangeTrigger.TriggerInstance.hasItems(MagicNpcsItems.SCHOOL_TOME.get()));
        futures.add(savePlain(cache, FieldAdvancements.ROOT, root));

        // 2. field/supply — give wraps to a helper (parent: root)
        Advancement.Builder supply = childNode(FieldAdvancements.ROOT, MagicNpcsItems.FIELD_WRAP.get(),
                "supply", FrameType.TASK);
        futures.add(savePlain(cache, FieldAdvancements.SUPPLY, supply));

        // 3. field/learn — learn a new magical lesson (parent: root, conditional on irons_spellbooks!)
        Advancement.Builder learn = childNode(FieldAdvancements.ROOT, Items.BOOK,
                "learn", FrameType.TASK);
        futures.add(saveIronsConditional(cache, FieldAdvancements.LEARN, learn));

        // 4. field/teach — equip any lesson on a helper (parent: root)
        Advancement.Builder teach = childNode(FieldAdvancements.ROOT, Items.PAPER,
                "teach", FrameType.TASK);
        futures.add(savePlain(cache, FieldAdvancements.TEACH, teach));

        // 5. field/rescue — witness trained helper rescue within 16 blocks (parent: teach)
        Advancement.Builder rescue = childNode(FieldAdvancements.TEACH, Items.GOLDEN_APPLE,
                "rescue", FrameType.GOAL);
        futures.add(savePlain(cache, FieldAdvancements.RESCUE, rescue));

        // 6. field/defend — witness trained defender tactical shot within 16 blocks (parent: teach, conditional on Iron's!)
        Advancement.Builder defend = childNode(FieldAdvancements.TEACH, Items.ARROW,
                "defend", FrameType.GOAL);
        futures.add(saveIronsConditional(cache, FieldAdvancements.DEFEND, defend));

        return CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new));
    }

    private static Advancement.Builder childNode(ResourceLocation parentId, ItemLike icon,
                                                 String keySuffix, FrameType frame) {
        return Advancement.Builder.advancement()
                .parent(parentId)
                .display(icon,
                        Component.translatable("advancement.magicnpcs.field." + keySuffix + ".title"),
                        Component.translatable("advancement.magicnpcs.field." + keySuffix + ".desc"),
                        null, frame, true, true, false)
                .addCriterion("done", new ImpossibleTrigger.TriggerInstance());
    }

    private CompletableFuture<?> savePlain(CachedOutput cache, ResourceLocation id, Advancement.Builder builder) {
        JsonObject json = builder.serializeToJson();
        return DataProvider.saveStable(cache, json, path.json(id));
    }

    private CompletableFuture<?> saveIronsConditional(CachedOutput cache, ResourceLocation id, Advancement.Builder builder) {
        JsonObject json = ConditionalAdvancement.builder()
                .addCondition(new ModLoadedCondition("irons_spellbooks"))
                .addAdvancement(builder)
                .write();
        return DataProvider.saveStable(cache, json, path.json(id));
    }

    @Override
    public String getName() {
        return "Magic NPCs field advancements";
    }
}
