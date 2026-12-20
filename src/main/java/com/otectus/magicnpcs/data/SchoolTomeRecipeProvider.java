package com.otectus.magicnpcs.data;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.otectus.magicnpcs.MagicNpcs;
import com.otectus.magicnpcs.registry.MagicNpcsItems;
import net.minecraft.advancements.Advancement;
import net.minecraft.advancements.AdvancementRewards;
import net.minecraft.advancements.RequirementsStrategy;
import net.minecraft.advancements.critereon.InventoryChangeTrigger;
import net.minecraft.advancements.critereon.RecipeUnlockedTrigger;
import net.minecraft.data.PackOutput;
import net.minecraft.data.recipes.FinishedRecipe;
import net.minecraft.data.recipes.RecipeCategory;
import net.minecraft.data.recipes.RecipeProvider;
import net.minecraft.data.recipes.ShapedRecipeBuilder;
import net.minecraft.data.recipes.ShapelessRecipeBuilder;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraftforge.common.crafting.ConditionalAdvancement;
import net.minecraftforge.common.crafting.ConditionalRecipe;
import net.minecraftforge.common.crafting.conditions.AndCondition;
import net.minecraftforge.common.crafting.conditions.ICondition;
import net.minecraftforge.common.crafting.conditions.ItemExistsCondition;
import net.minecraftforge.common.crafting.conditions.ModLoadedCondition;
import net.minecraftforge.common.crafting.conditions.NotCondition;

import java.util.function.Consumer;

/**
 * Crafting recipes and matching conditional discovery unlocks for School Tome and Field Wrap
 * (§10 R15).
 *
 * <p>Preserves both existing School Tome recipe IDs ({@code magicnpcs:school_tome_irons} and
 * {@code magicnpcs:school_tome}) under complementary Forge conditions, with matching conditional
 * recipe-unlock advancements so a missing conditional recipe is never awarded. Adds the shapeless
 * {@code magicnpcs:field_wrap} recipe ({@code #minecraft:wool} + {@code minecraft:string} &rarr; 4).
 */
public final class SchoolTomeRecipeProvider extends RecipeProvider {

    private static final String IRONS = "irons_spellbooks";
    private static final String ARCANE_ESSENCE = "arcane_essence";
    private static final String BLANK_RUNE = "blank_rune";

    public SchoolTomeRecipeProvider(PackOutput output) {
        super(output);
    }

    @Override
    protected void buildRecipes(Consumer<FinishedRecipe> consumer) {
        ICondition ironsAvailable = new AndCondition(
                new ModLoadedCondition(IRONS),
                new ItemExistsCondition(IRONS, ARCANE_ESSENCE),
                new ItemExistsCondition(IRONS, BLANK_RUNE));
        ICondition ironsUnavailable = new NotCondition(ironsAvailable);

        ResourceLocation ironsRecipeId = id("school_tome_irons");
        ResourceLocation vanillaRecipeId = id("school_tome");

        Advancement.Builder ironsUnlock = Advancement.Builder.advancement()
                .parent(new ResourceLocation("minecraft", "recipes/root"))
                .addCriterion("has_book", InventoryChangeTrigger.TriggerInstance.hasItems(Items.BOOK))
                .addCriterion("has_the_recipe", RecipeUnlockedTrigger.unlocked(ironsRecipeId))
                .rewards(AdvancementRewards.Builder.recipe(ironsRecipeId))
                .requirements(RequirementsStrategy.OR);

        ConditionalRecipe.builder()
                .addCondition(ironsAvailable)
                .addRecipe(ironsVariant())
                .setAdvancement(id("recipes/tools/school_tome_irons"),
                        ConditionalAdvancement.builder()
                                .addCondition(ironsAvailable)
                                .addAdvancement(ironsUnlock))
                .build(consumer, ironsRecipeId);

        Advancement.Builder vanillaUnlock = Advancement.Builder.advancement()
                .parent(new ResourceLocation("minecraft", "recipes/root"))
                .addCriterion("has_amethyst_shard", InventoryChangeTrigger.TriggerInstance.hasItems(Items.AMETHYST_SHARD))
                .addCriterion("has_book", InventoryChangeTrigger.TriggerInstance.hasItems(Items.BOOK))
                .addCriterion("has_the_recipe", RecipeUnlockedTrigger.unlocked(vanillaRecipeId))
                .rewards(AdvancementRewards.Builder.recipe(vanillaRecipeId))
                .requirements(RequirementsStrategy.OR);

        ConditionalRecipe.builder()
                .addCondition(ironsUnavailable)
                .addRecipe(vanillaVariant())
                .setAdvancement(id("recipes/tools/school_tome"),
                        ConditionalAdvancement.builder()
                                .addCondition(ironsUnavailable)
                                .addAdvancement(vanillaUnlock))
                .build(consumer, vanillaRecipeId);

        // Field Wrap: 1 #minecraft:wool + 1 minecraft:string -> 4 magicnpcs:field_wrap (§10 R15).
        ShapelessRecipeBuilder.shapeless(RecipeCategory.TOOLS, MagicNpcsItems.FIELD_WRAP.get(), 4)
                .requires(ItemTags.WOOL)
                .requires(Items.STRING)
                .unlockedBy("has_string", InventoryChangeTrigger.TriggerInstance.hasItems(Items.STRING))
                .save(consumer, id("field_wrap"));
    }

    private static FinishedRecipe ironsVariant() {
        JsonObject json = new JsonObject();
        JsonArray pattern = new JsonArray();
        pattern.add(" e ");
        pattern.add("rbr");
        pattern.add(" e ");
        json.add("pattern", pattern);

        JsonObject key = new JsonObject();
        key.add("e", ingredient(IRONS + ":" + ARCANE_ESSENCE));
        key.add("r", ingredient(IRONS + ":" + BLANK_RUNE));
        key.add("b", ingredient("minecraft:book"));
        json.add("key", key);

        JsonObject result = new JsonObject();
        result.addProperty("item", MagicNpcsItems.SCHOOL_TOME.getId().toString());
        json.add("result", result);

        return new RawRecipe(id("school_tome_irons"), json);
    }

    private static Consumer<Consumer<FinishedRecipe>> vanillaVariant() {
        return consumer -> ShapedRecipeBuilder
                .shaped(RecipeCategory.TOOLS, MagicNpcsItems.SCHOOL_TOME.get())
                .pattern(" a ")
                .pattern("lbl")
                .pattern(" a ")
                .define('a', Items.AMETHYST_SHARD)
                .define('l', Items.LAPIS_LAZULI)
                .define('b', Items.BOOK)
                .unlockedBy("has_amethyst_shard",
                        InventoryChangeTrigger.TriggerInstance.hasItems(Items.AMETHYST_SHARD))
                .save(consumer, id("school_tome_vanilla"));
    }

    private static JsonObject ingredient(String itemId) {
        JsonObject o = new JsonObject();
        o.addProperty("item", itemId);
        return o;
    }

    private static ResourceLocation id(String path) {
        return new ResourceLocation(MagicNpcs.MODID, path);
    }

    private record RawRecipe(ResourceLocation id, JsonObject json) implements FinishedRecipe {
        @Override
        public void serializeRecipeData(JsonObject target) {
            json.entrySet().forEach(e -> target.add(e.getKey(), e.getValue()));
        }

        @Override
        public ResourceLocation getId() {
            return id;
        }

        @Override
        public RecipeSerializer<?> getType() {
            return RecipeSerializer.SHAPED_RECIPE;
        }

        @Override
        public JsonObject serializeAdvancement() {
            return null;
        }

        @Override
        public ResourceLocation getAdvancementId() {
            return null;
        }
    }
}
