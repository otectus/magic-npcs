package com.otectus.magicnpcs.core.loadout;

import net.minecraft.resources.ResourceLocation;

import java.util.List;

/**
 * A resolved per-entity-type spellcaster loadout, parsed from
 * {@code data/<ns>/spellcasters/*.json} or synthesized from a resident role / magic school.
 */
public record SpellcasterLoadout(
        ResourceLocation entityType,
        ResourceLocation profession,
        double maxMana,
        double manaRegen,
        List<LoadoutEntry> spells,
        LoadoutEquipment equipment,
        LoadoutConditions conditions,
        int poolWeight,
        ResourceLocation source,
        boolean replace,
        boolean enabled,
        LoadoutSourceTier tier,
        Integer goalPriority,
        NativeAttackPolicy nativeAttack,
        Double casterChance,
        boolean allowTraining
) {
    /** Convenience for a loadout that applies to a whole entity type (no profession scoping). */
    public SpellcasterLoadout(ResourceLocation entityType, double maxMana, double manaRegen, List<LoadoutEntry> spells) {
        this(entityType, null, maxMana, manaRegen, spells);
    }

    /** Convenience for a profession-scoped loadout without equipment, context conditions, or pooling. */
    public SpellcasterLoadout(ResourceLocation entityType, ResourceLocation profession,
                              double maxMana, double manaRegen, List<LoadoutEntry> spells) {
        this(entityType, profession, maxMana, manaRegen, spells, null, null, 1, null, false);
    }

    /** Pre-0.6.0 shape. */
    public SpellcasterLoadout(ResourceLocation entityType, ResourceLocation profession,
                              double maxMana, double manaRegen, List<LoadoutEntry> spells,
                              LoadoutEquipment equipment, LoadoutConditions conditions,
                              int poolWeight, ResourceLocation source, boolean replace) {
        this(entityType, profession, maxMana, manaRegen, spells, equipment, conditions, poolWeight,
                source, replace, true, LoadoutSourceTier.DATAPACK, null, NativeAttackPolicy.COEXIST, null, false);
    }

    /** Pre-0.6.2 shape. */
    public SpellcasterLoadout(ResourceLocation entityType, ResourceLocation profession,
                              double maxMana, double manaRegen, List<LoadoutEntry> spells,
                              LoadoutEquipment equipment, LoadoutConditions conditions,
                              int poolWeight, ResourceLocation source, boolean replace, boolean enabled,
                              LoadoutSourceTier tier, Integer goalPriority, NativeAttackPolicy nativeAttack) {
        this(entityType, profession, maxMana, manaRegen, spells, equipment, conditions, poolWeight,
                source, replace, enabled, tier, goalPriority, nativeAttack, null, false);
    }

    /** 0.9.1 shape (defaults {@code allowTraining} to false unless built-in recruit). */
    public SpellcasterLoadout(ResourceLocation entityType, ResourceLocation profession,
                              double maxMana, double manaRegen, List<LoadoutEntry> spells,
                              LoadoutEquipment equipment, LoadoutConditions conditions,
                              int poolWeight, ResourceLocation source, boolean replace, boolean enabled,
                              LoadoutSourceTier tier, Integer goalPriority, NativeAttackPolicy nativeAttack,
                              Double casterChance) {
        this(entityType, profession, maxMana, manaRegen, spells, equipment, conditions, poolWeight,
                source, replace, enabled, tier, goalPriority, nativeAttack, casterChance,
                defaultAllowTraining(tier, entityType, source));
    }

    /**
     * §11 R09: {@code allow_training} defaults {@code false} for third-party files and {@code true}
     * for bundled recruit definitions. A pack override of the same ID has {@code tier == DATAPACK}
     * and therefore defaults {@code false}.
     */
    public static boolean defaultAllowTraining(LoadoutSourceTier tier, ResourceLocation entityType,
                                               ResourceLocation source) {
        return tier == LoadoutSourceTier.BUILT_IN
                && entityType != null
                && "recruits".equals(entityType.getNamespace())
                && source != null
                && "magicnpcs".equals(source.getNamespace());
    }

    /** A copy of this loadout tagged with the datapack file it came from (set on load). */
    public SpellcasterLoadout withSource(ResourceLocation src) {
        return new SpellcasterLoadout(entityType, profession, maxMana, manaRegen, spells, equipment,
                conditions, poolWeight, src, replace, enabled, tier, goalPriority, nativeAttack,
                casterChance, allowTraining);
    }

    /** A copy of this loadout tagged with the source tier resolved from the {@code ResourceManager}. */
    public SpellcasterLoadout withTier(LoadoutSourceTier newTier) {
        return new SpellcasterLoadout(entityType, profession, maxMana, manaRegen, spells, equipment,
                conditions, poolWeight, source, replace, enabled, newTier, goalPriority, nativeAttack,
                casterChance, allowTraining);
    }

    /** A copy with an explicit {@code allowTraining} flag. */
    public SpellcasterLoadout withAllowTraining(boolean allow) {
        return new SpellcasterLoadout(entityType, profession, maxMana, manaRegen, spells, equipment,
                conditions, poolWeight, source, replace, enabled, tier, goalPriority, nativeAttack,
                casterChance, allow);
    }

    /**
     * A stable digest hint of runtime behaviour (note: per R02, full semantic equality also compares
     * canonical resolved state rather than relying on this hash alone).
     */
    public String contentHash() {
        StringBuilder sb = new StringBuilder(128);
        sb.append(entityType).append('|').append(profession).append('|')
                .append(maxMana).append('|').append(manaRegen).append('|')
                .append(poolWeight).append('|').append(replace).append('|').append(enabled).append('|')
                .append(goalPriority).append('|').append(nativeAttack).append('|').append(casterChance)
                .append('|').append(allowTraining).append('|')
                .append(equipment).append('|').append(conditions).append('|');
        for (LoadoutEntry e : spells) {
            sb.append(e).append(';');
        }
        return Integer.toHexString(sb.toString().hashCode());
    }

    /** The load-time grouping key for override resolution: the optional profession (null = generic). */
    public ResourceLocation effectiveKey() {
        return profession;
    }
}
