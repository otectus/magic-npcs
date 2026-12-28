package com.otectus.magicnpcs.core.loadout;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import net.minecraft.resources.ResourceLocation;

import java.util.Locale;

/**
 * The JSON field names and serialization for spellcaster loadouts, shared by the
 * datapack loader ({@link LoadoutManager}) and the data generator so the read and
 * write sides can never drift. Vanilla-only (Gson + core records — no Iron's).
 */
public final class LoadoutJson {
    public static final String ENTITY_TYPE = "entity_type";
    public static final String PROFESSION = "profession";
    public static final String MAX_MANA = "max_mana";
    public static final String MANA_REGEN = "mana_regen";
    public static final String SPELLS = "spells";
    public static final String SPELL = "spell";
    public static final String LEVEL = "level";
    public static final String WEIGHT = "weight";
    public static final String MIN_RANGE = "min_range";
    public static final String MAX_RANGE = "max_range";
    public static final String SAFETY_RADIUS = "safety_radius";
    public static final String ROLE = "role";
    public static final String CAST_CHANCE = "cast_chance";
    public static final String COOLDOWN = "cooldown";
    public static final String COOLDOWN_MULTIPLIER = "cooldown_multiplier";
    public static final String WINDUP = "windup";
    /** Absolute native cast duration in ticks for this spell; highest precedence. */
    public static final String CAST_TIME = "cast_time";
    /** Multiplier on Iron's effective cast time for this spell. */
    public static final String CAST_TIME_MULTIPLIER = "cast_time_multiplier";

    // Per-spell held-item requirement (0.6.0, restored in 0.6.2 — audit REL-002). All optional.
    /** {@code true} gates this spell on the caster holding one of {@link #REQUIRED_ITEMS}. */
    public static final String REQUIRE_HELD_ITEM = "require_held_item";
    /** Item ids and/or {@code #tag} references satisfying {@link #REQUIRE_HELD_ITEM}. */
    public static final String REQUIRED_ITEMS = "required_items";
    /** {@code main}, {@code off}, or {@code either} (default) — which hand must hold it. */
    public static final String REQUIRED_HAND = "required_hand";

    // Per-loadout weighted starting equipment (0.5.0). All optional.
    public static final String EQUIPMENT = "equipment";
    public static final String MAINHAND = "mainhand";
    public static final String OFFHAND = "offhand";
    public static final String ITEM = "item";
    public static final String CHANCE = "chance";
    public static final String ONLY_IF_EMPTY = "only_if_empty";

    // Loadout-level context gate + pooling (0.4.0).
    public static final String CONDITIONS = "conditions";
    public static final String POOL_WEIGHT = "pool_weight";
    // Explicit override (0.5.0): clears lower-priority loadouts for the same entity_type+profession key.
    public static final String REPLACE = "replace";

    // Loadout-level control (0.6.0). All optional; omitting one keeps 0.5.0 behaviour.
    /** {@code false} makes the loadout inert (and, with {@code replace}, suppresses its whole group). */
    public static final String ENABLED = "enabled";
    /** {@code GoalSelector} priority for this loadout's casting goal; omitted = general.castingGoalPriority. */
    public static final String GOAL_PRIORITY = "goal_priority";
    /** {@code coexist} (default) / {@code suppress} / {@code yield} — see NativeAttackPolicy. */
    public static final String NATIVE_ATTACK = "native_attack";
    /**
     * Probability [0..1] that an individual NPC of this type becomes a caster at all (0.6.0, restored
     * in 0.6.2 — audit REL-002). Rolled <b>once</b> per NPC and persisted, so a reload never re-rolls it.
     */
    public static final String CASTER_CHANCE = "caster_chance";
    /** Whether non-operators with edit authority may replace/stop/train an NPC using this loadout (0.9.2). */
    public static final String ALLOW_TRAINING = "allow_training";
    /** Optional per-loadout shared per-caster recovery floor in ticks between any two spells (0.9.4). */
    public static final String GLOBAL_CAST_COOLDOWN = "global_cast_cooldown";
    /** Optional declarative encounter phases array (0.9.4 F-02). */
    public static final String PHASES = "phases";
    /** Optional phase id a spell entry belongs to (0.9.4 F-02). */
    public static final String PHASE = "phase";
    public static final String PHASE_ID = "id";
    public static final String PHASE_PRIORITY = "priority";
    public static final String PHASE_ONCE = "once";
    public static final String PHASE_HYSTERESIS = "hysteresis";
    /** Explicit recipient family for a spell entry: enemy|self|ally|self_area (0.9.2). */
    public static final String RECIPIENT = "recipient";
    /** Maximum ally health ratio (0,1] for ally-healing entries (0.9.2). */
    public static final String RECIPIENT_HEALTH_AT_MOST = "recipient_health_at_most";
    /** Maximum ally search radius [1,12] intersected with max_range (0.9.2). */
    public static final String ALLY_RADIUS = "ally_radius";
    /** Resident-role-only self support trigger mode (ordinary|injured_recently|wounded_self). */
    public static final String TRIGGER = "trigger";
    /** Resident-role-only self health ratio threshold (0,1]. */
    public static final String SELF_THRESHOLD = "self_threshold";
    public static final String COND_DIMENSIONS = "dimensions";
    public static final String COND_BIOMES = "biomes";
    public static final String COND_DIFFICULTIES = "difficulties";
    public static final String COND_TIME = "time";
    public static final String COND_MIN_Y = "min_y";
    public static final String COND_MAX_Y = "max_y";
    public static final String COND_REQUIRE_RAID = "require_raid";
    public static final String COND_REQUIRE_STORM = "require_storm";
    public static final String COND_MOON_PHASES = "moon_phases";

    // NPC-framework trait gate (0.7.x). Matched against the ids NpcAdapters reports for the mob, e.g.
    // customnpcs:job/guard, so a pack can scope a loadout by the NPC mod's own configuration.
    public static final String COND_NPC_TRAITS = "npc_traits";
    /** Every listed trait must be present. */
    public static final String TRAITS_ALL_OF = "all_of";
    /** At least one listed trait must be present. */
    public static final String TRAITS_ANY_OF = "any_of";
    /** No listed trait may be present. */
    public static final String TRAITS_NONE_OF = "none_of";

    // Per-spell reactive condition (0.4.0; inverse HP bounds added in 0.9.4).
    public static final String CONDITION = "condition";
    public static final String CON_SELF_HP_BELOW = "self_hp_below";
    public static final String CON_SELF_HP_AT_OR_ABOVE = "self_hp_at_or_above";
    public static final String CON_TARGET_HP_BELOW = "target_hp_below";
    public static final String CON_TARGET_HP_AT_OR_ABOVE = "target_hp_at_or_above";
    public static final String CON_ENEMIES_WITHIN = "enemies_within";
    public static final String CON_ENEMIES_RADIUS = "enemies_radius";
    public static final String CON_WHEN_RECENTLY_HURT = "when_recently_hurt";
    public static final String CON_RECENT_DAMAGE_WINDOW = "recent_damage_window";

    private LoadoutJson() {}

    public static JsonObject toJson(SpellcasterLoadout loadout) {
        JsonObject o = new JsonObject();
        o.addProperty(ENTITY_TYPE, loadout.entityType().toString());
        if (loadout.profession() != null) {
            o.addProperty(PROFESSION, loadout.profession().toString());
        }
        o.addProperty(MAX_MANA, loadout.maxMana());
        o.addProperty(MANA_REGEN, loadout.manaRegen());
        // Optional pooling/context fields: written only when non-default so existing loadouts round-trip unchanged.
        if (loadout.poolWeight() != 1) {
            o.addProperty(POOL_WEIGHT, loadout.poolWeight());
        }
        if (loadout.replace()) {
            o.addProperty(REPLACE, true);
        }
        if (!loadout.enabled()) {
            o.addProperty(ENABLED, false);
        }
        if (loadout.goalPriority() != null) {
            o.addProperty(GOAL_PRIORITY, loadout.goalPriority());
        }
        if (loadout.casterChance() != null) {
            o.addProperty(CASTER_CHANCE, loadout.casterChance());
        }
        if (loadout.allowTraining()) {
            o.addProperty(ALLOW_TRAINING, true);
        }
        if (loadout.globalCastCooldownTicks() != null) {
            o.addProperty(GLOBAL_CAST_COOLDOWN, loadout.globalCastCooldownTicks());
        }
        if (loadout.phases() != null && !loadout.phases().isEmpty()) {
            JsonArray phasesArr = new JsonArray();
            for (LoadoutPhase phase : loadout.phases()) {
                phasesArr.add(toJson(phase));
            }
            o.add(PHASES, phasesArr);
        }
        if (loadout.nativeAttack() != null && loadout.nativeAttack() != NativeAttackPolicy.COEXIST) {
            o.addProperty(NATIVE_ATTACK, loadout.nativeAttack().jsonValue());
        }
        if (loadout.equipment() != null) {
            o.add(EQUIPMENT, toJson(loadout.equipment()));
        }
        if (loadout.conditions() != null) {
            o.add(CONDITIONS, toJson(loadout.conditions()));
        }
        JsonArray spells = new JsonArray();
        for (LoadoutEntry entry : loadout.spells()) {
            spells.add(toJson(entry));
        }
        o.add(SPELLS, spells);
        return o;
    }

    public static JsonObject toJson(LoadoutConditions c) {
        JsonObject o = new JsonObject();
        if (c.dimensions() != null && !c.dimensions().isEmpty()) {
            o.add(COND_DIMENSIONS, stringArray(c.dimensions().stream().map(Object::toString).toList()));
        }
        if (c.biomes() != null && !c.biomes().isEmpty()) {
            o.add(COND_BIOMES, stringArray(c.biomes()));
        }
        if (c.difficulties() != null && !c.difficulties().isEmpty()) {
            o.add(COND_DIFFICULTIES, stringArray(c.difficulties().stream()
                    .map(d -> d.getKey()).toList()));
        }
        if (c.time() != null && c.time() != LoadoutConditions.TimeOfDay.ANY) {
            o.addProperty(COND_TIME, c.time().name().toLowerCase(Locale.ROOT));
        }
        if (c.minY() != null) {
            o.addProperty(COND_MIN_Y, c.minY());
        }
        if (c.maxY() != null) {
            o.addProperty(COND_MAX_Y, c.maxY());
        }
        if (c.requireRaid() != null) {
            o.addProperty(COND_REQUIRE_RAID, c.requireRaid());
        }
        if (c.requireStorm() != null) {
            o.addProperty(COND_REQUIRE_STORM, c.requireStorm());
        }
        if (c.moonPhases() != null && !c.moonPhases().isEmpty()) {
            JsonArray phases = new JsonArray();
            c.moonPhases().forEach(phases::add);
            o.add(COND_MOON_PHASES, phases);
        }
        JsonObject traits = new JsonObject();
        addTraits(traits, TRAITS_ALL_OF, c.traitsAllOf());
        addTraits(traits, TRAITS_ANY_OF, c.traitsAnyOf());
        addTraits(traits, TRAITS_NONE_OF, c.traitsNoneOf());
        if (!traits.entrySet().isEmpty()) {
            o.add(COND_NPC_TRAITS, traits);
        }
        return o;
    }

    private static void addTraits(JsonObject out, String key, java.util.Set<ResourceLocation> traits) {
        if (traits != null && !traits.isEmpty()) {
            out.add(key, stringArray(traits.stream().map(Object::toString).toList()));
        }
    }

    public static JsonObject toJson(LoadoutEquipment e) {
        JsonObject o = new JsonObject();
        if (e.mainhand() != null && !e.mainhand().isEmpty()) {
            o.add(MAINHAND, weightedItems(e.mainhand()));
        }
        if (e.offhand() != null && !e.offhand().isEmpty()) {
            o.add(OFFHAND, weightedItems(e.offhand()));
        }
        o.addProperty(CHANCE, e.chance());
        o.addProperty(ONLY_IF_EMPTY, e.onlyIfEmpty());
        return o;
    }

    private static JsonArray weightedItems(java.util.List<LoadoutEquipment.WeightedItem> items) {
        JsonArray arr = new JsonArray();
        for (LoadoutEquipment.WeightedItem w : items) {
            // Weight 1 round-trips as the bare-string shorthand; anything else as {item, weight}.
            if (w.weight() == 1) {
                arr.add(new JsonPrimitive(w.item().toString()));
            } else {
                JsonObject io = new JsonObject();
                io.addProperty(ITEM, w.item().toString());
                io.addProperty(WEIGHT, w.weight());
                arr.add(io);
            }
        }
        return arr;
    }

    private static JsonArray stringArray(java.util.List<String> values) {
        JsonArray arr = new JsonArray();
        values.forEach(v -> arr.add(new JsonPrimitive(v)));
        return arr;
    }

    public static JsonObject toJson(LoadoutEntry entry) {
        JsonObject o = new JsonObject();
        o.addProperty(SPELL, entry.spell().toString());
        o.addProperty(LEVEL, entry.level());
        o.addProperty(WEIGHT, entry.weight());
        o.addProperty(MIN_RANGE, entry.minRange());
        o.addProperty(MAX_RANGE, entry.maxRange());
        o.addProperty(SAFETY_RADIUS, entry.safetyRadius());
        o.addProperty(ROLE, entry.role().name().toLowerCase(Locale.ROOT));
        // Optional tuning fields: written only when set, so loadouts that rely on global
        // defaults round-trip unchanged.
        if (entry.castChance() != null) {
            o.addProperty(CAST_CHANCE, entry.castChance());
        }
        if (entry.cooldownTicks() != null) {
            o.addProperty(COOLDOWN, entry.cooldownTicks());
        }
        if (entry.cooldownMultiplier() != null) {
            o.addProperty(COOLDOWN_MULTIPLIER, entry.cooldownMultiplier());
        }
        if (entry.castTimeTicks() != null) {
            o.addProperty(CAST_TIME, entry.castTimeTicks());
        }
        if (entry.castTimeMultiplier() != null) {
            o.addProperty(CAST_TIME_MULTIPLIER, entry.castTimeMultiplier());
        }
        if (entry.windupTicks() != null) {
            o.addProperty(WINDUP, entry.windupTicks());
        }
        if (entry.condition() != null) {
            o.add(CONDITION, toJson(entry.condition()));
        }
        if (entry.requireHeldItem()) {
            o.addProperty(REQUIRE_HELD_ITEM, true);
        }
        if (entry.requiredItems() != null && !entry.requiredItems().isEmpty()) {
            o.add(REQUIRED_ITEMS, stringArray(entry.requiredItems()));
        }
        if (entry.requiredHand() != null && entry.requiredHand() != LoadoutEntry.HandRequirement.EITHER) {
            o.addProperty(REQUIRED_HAND, entry.requiredHand().jsonValue());
        }
        if (entry.recipient() != null) {
            o.addProperty(RECIPIENT, entry.recipient().jsonValue());
        }
        if (entry.recipientHealthAtMost() != null) {
            o.addProperty(RECIPIENT_HEALTH_AT_MOST, entry.recipientHealthAtMost());
        }
        if (entry.allyRadius() != null) {
            o.addProperty(ALLY_RADIUS, entry.allyRadius());
        }
        if (entry.residentTrigger() != null && entry.residentTrigger() != LoadoutEntry.ResidentTrigger.ORDINARY) {
            o.addProperty(TRIGGER, entry.residentTrigger().jsonValue());
        }
        if (entry.selfThreshold() != null) {
            o.addProperty(SELF_THRESHOLD, entry.selfThreshold());
        }
        if (entry.phase() != null && !entry.phase().isBlank()) {
            o.addProperty(PHASE, entry.phase());
        }
        return o;
    }

    public static JsonObject toJson(LoadoutPhase p) {
        JsonObject o = new JsonObject();
        o.addProperty(PHASE_ID, p.id());
        if (p.priority() != 0) {
            o.addProperty(PHASE_PRIORITY, p.priority());
        }
        if (p.condition() != null && !p.condition().isEmpty()) {
            o.add(CONDITION, toJson(p.condition()));
        }
        if (p.once()) {
            o.addProperty(PHASE_ONCE, true);
        }
        if (p.hysteresis() > 0.0D) {
            o.addProperty(PHASE_HYSTERESIS, p.hysteresis());
        }
        if (p.cooldownMultiplier() != null) {
            o.addProperty(COOLDOWN_MULTIPLIER, p.cooldownMultiplier());
        }
        if (p.globalCastCooldownTicks() != null) {
            o.addProperty(GLOBAL_CAST_COOLDOWN, p.globalCastCooldownTicks());
        }
        return o;
    }

    public static JsonObject toJson(CastCondition c) {
        JsonObject o = new JsonObject();
        if (c.selfHpBelow() != null) {
            o.addProperty(CON_SELF_HP_BELOW, c.selfHpBelow());
        }
        if (c.selfHpAtOrAbove() != null) {
            o.addProperty(CON_SELF_HP_AT_OR_ABOVE, c.selfHpAtOrAbove());
        }
        if (c.targetHpBelow() != null) {
            o.addProperty(CON_TARGET_HP_BELOW, c.targetHpBelow());
        }
        if (c.targetHpAtOrAbove() != null) {
            o.addProperty(CON_TARGET_HP_AT_OR_ABOVE, c.targetHpAtOrAbove());
        }
        if (c.enemiesWithin() != null) {
            o.addProperty(CON_ENEMIES_WITHIN, c.enemiesWithin());
        }
        if (c.enemiesRadius() != null) {
            o.addProperty(CON_ENEMIES_RADIUS, c.enemiesRadius());
        }
        if (c.whenRecentlyHurt() != null) {
            o.addProperty(CON_WHEN_RECENTLY_HURT, c.whenRecentlyHurt());
        }
        if (c.recentDamageWindow() != null) {
            o.addProperty(CON_RECENT_DAMAGE_WINDOW, c.recentDamageWindow());
        }
        return o;
    }
}
