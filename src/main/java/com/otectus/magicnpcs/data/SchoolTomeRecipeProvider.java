package com.otectus.magicnpcs.data;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import com.otectus.magicnpcs.MagicNpcs;
import com.otectus.magicnpcs.registry.MagicNpcsItems;
import net.minecraft.advancements.Advancement;
import net.minecraft.advancements.AdvancementRequirements;
import net.minecraft.advancements.AdvancementRewards;
import net.minecraft.advancements.critereon.InventoryChangeTrigger;
import net.minecraft.advancements.critereon.RecipeUnlockedTrigger;
import net.minecraft.core.HolderLookup;
import net.minecraft.data.CachedOutput;
import net.minecraft.data.DataProvider;
import net.minecraft.data.PackOutput;
import net.minecraft.data.advancements.AdvancementSubProvider;
import net.minecraft.data.recipes.RecipeCategory;
import net.minecraft.data.recipes.RecipeOutput;
import net.minecraft.data.recipes.RecipeProvider;
import net.minecraft.data.recipes.ShapedRecipeBuilder;
import net.minecraft.data.recipes.ShapelessRecipeBuilder;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.common.conditions.AndCondition;
import net.neoforged.neoforge.common.conditions.ICondition;
import net.neoforged.neoforge.common.conditions.ItemExistsCondition;
import net.neoforged.neoforge.common.conditions.ModLoadedCondition;
import net.neoforged.neoforge.common.conditions.NotCondition;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Crafting recipes and matching conditional discovery unlocks for School Tome and Field Wrap
 * (§10 R15) on NeoForge 1.21.1.
 *
 * <p>Preserves both existing School Tome recipe IDs ({@code magicnpcs:school_tome_irons} and
 * {@code magicnpcs:school_tome}) under complementary NeoForge conditions, with matching conditional
 * recipe-unlock advancements under singular {@code data/magicnpcs/recipe/} and
 * {@code data/magicnpcs/advancement/recipes/tools/}.
 */
public final class SchoolTomeRecipeProvider extends RecipeProvider {

    private static final String IRONS = "irons_spellbooks";
    private static final String ARCANE_ESSENCE = "arcane_essence";
    private static final String BLANK_RUNE = "blank_rune";

    private final PackOutput.PathProvider recipePath;
    private final PackOutput.PathProvider advancementPath;
    private final CompletableFuture<HolderLookup.Provider> registries;

    public SchoolTomeRecipeProvider(PackOutput output, CompletableFuture<HolderLookup.Provider> registries) {
        super(output, registries);
        this.recipePath = output.createPathProvider(PackOutput.Target.DATA_PACK, "recipe");
        this.advancementPath = output.createPathProvider(PackOutput.Target.DATA_PACK, "advancement");
        this.registries = registries;
    }

    private static ICondition ironsAvailable() {
        return new AndCondition(List.of(
                new ModLoadedCondition(IRONS),
                new ItemExistsCondition(IRONS, ARCANE_ESSENCE),
                new ItemExistsCondition(IRONS, BLANK_RUNE)));
    }

    @Override
    protected void buildRecipes(RecipeOutput output) {
        ICondition ironsUnavailable = new NotCondition(ironsAvailable());

        // Vanilla fallback School Tome recipe (loaded only when Iron's or its items are absent).
        ShapedRecipeBuilder.shaped(RecipeCategory.TOOLS, MagicNpcsItems.SCHOOL_TOME.get())
                .pattern(" a ")
                .pattern("lbl")
                .pattern(" a ")
                .define('a', Items.AMETHYST_SHARD)
                .define('l', Items.LAPIS_LAZULI)
                .define('b', Items.BOOK)
                .unlockedBy("has_amethyst_shard",
                        InventoryChangeTrigger.TriggerInstance.hasItems(Items.AMETHYST_SHARD))
                .unlockedBy("has_book",
                        InventoryChangeTrigger.TriggerInstance.hasItems(Items.BOOK))
                .save(output.withConditions(ironsUnavailable), id("school_tome"));

        // Field Wrap: 1 #minecraft:wool + 1 minecraft:string -> 4 magicnpcs:field_wrap (§10 R15).
        ShapelessRecipeBuilder.shapeless(RecipeCategory.TOOLS, MagicNpcsItems.FIELD_WRAP.get(), 4)
                .requires(ItemTags.WOOL)
                .requires(Items.STRING)
                .unlockedBy("has_string", InventoryChangeTrigger.TriggerInstance.hasItems(Items.STRING))
                .save(output, id("field_wrap"));
    }

    @Override
    public CompletableFuture<?> run(CachedOutput cache, HolderLookup.Provider lookup) {
        CompletableFuture<?> base = super.run(cache, lookup);
        ResourceLocation ironsRecipeId = id("school_tome_irons");
        ICondition cond = ironsAvailable();

        // Iron's-variant School Tome recipe written with raw item ids so vanilla runData needs no Iron's.
        JsonObject recipeJson = new JsonObject();
        ICondition.writeConditions(lookup, recipeJson, cond);
        recipeJson.addProperty("type", "minecraft:crafting_shaped");
        recipeJson.addProperty("category", "equipment");
        JsonArray pattern = new JsonArray();
        pattern.add(" e ");
        pattern.add("rbr");
        pattern.add(" e ");
        recipeJson.add("pattern", pattern);

        JsonObject key = new JsonObject();
        key.add("e", ingredient(IRONS + ":" + ARCANE_ESSENCE));
        key.add("r", ingredient(IRONS + ":" + BLANK_RUNE));
        key.add("b", ingredient("minecraft:book"));
        recipeJson.add("key", key);

        JsonObject result = new JsonObject();
        result.addProperty("id", MagicNpcsItems.SCHOOL_TOME.getId().toString());
        result.addProperty("count", 1);
        recipeJson.add("result", result);

        // Matching conditional recipe-unlock advancement.
        Advancement ironsAdv = Advancement.Builder.recipeAdvancement()
                .parent(AdvancementSubProvider.createPlaceholder("minecraft:recipes/root"))
                .addCriterion("has_book", InventoryChangeTrigger.TriggerInstance.hasItems(Items.BOOK))
                .addCriterion("has_the_recipe", RecipeUnlockedTrigger.unlocked(ironsRecipeId))
                .rewards(AdvancementRewards.Builder.recipe(ironsRecipeId))
                .requirements(AdvancementRequirements.Strategy.OR)
                .build(id("recipes/tools/school_tome_irons"))
                .value();
        JsonObject advJson = Advancement.CODEC.encodeStart(
                lookup.createSerializationContext(JsonOps.INSTANCE), ironsAdv).getOrThrow().getAsJsonObject();
        ICondition.writeConditions(lookup, advJson, cond);

        return CompletableFuture.allOf(
                base,
                DataProvider.saveStable(cache, recipeJson, recipePath.json(ironsRecipeId)),
                DataProvider.saveStable(cache, advJson, advancementPath.json(id("recipes/tools/school_tome_irons")))
        );
    }

    private static JsonObject ingredient(String itemId) {
        JsonObject o = new JsonObject();
        o.addProperty("item", itemId);
        return o;
    }

    private static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath(MagicNpcs.MODID, path);
    }
}
