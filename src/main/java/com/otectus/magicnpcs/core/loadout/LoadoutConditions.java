package com.otectus.magicnpcs.core.loadout;

import com.otectus.magicnpcs.core.adapter.NpcAdapters;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;

import java.util.List;
import java.util.Set;

/**
 * Optional context gate on a {@link SpellcasterLoadout}: world conditions that must hold
 * for the loadout to apply to a mob. Evaluated when the mob spawns / loads, so a pack can
 * make e.g. nether mobs cast fire, surface mobs cast only at night, or a variant appear
 * only during a raid. All fields are optional; an unset field is not checked, so an empty
 * block always passes. Vanilla-only (no Iron's).
 *
 * @param dimensions  allowed dimension ids (e.g. {@code minecraft:the_nether}); any if empty
 * @param biomes      allowed biome ids or {@code #biome-tags} (e.g. {@code #minecraft:is_forest}); any if empty
 * @param difficulties allowed world difficulties; any if empty
 * @param time        DAY / NIGHT / ANY
 * @param minY        inclusive minimum block-Y (null = no floor)
 * @param maxY        inclusive maximum block-Y (null = no ceiling)
 * @param requireRaid require an active raid at the mob's position
 * @param requireStorm require the world to be thundering
 * @param moonPhases  allowed moon phases 0..7; any if empty
 * @param traitsAllOf  NPC-framework traits (see {@code NpcAdapter#traits}) the mob must have all of; unconstrained if empty
 * @param traitsAnyOf  traits the mob must have at least one of; unconstrained if empty
 * @param traitsNoneOf traits the mob must have none of; unconstrained if empty
 */
public record LoadoutConditions(
        List<ResourceLocation> dimensions,
        List<String> biomes,
        Set<Difficulty> difficulties,
        TimeOfDay time,
        Integer minY,
        Integer maxY,
        Boolean requireRaid,
        Boolean requireStorm,
        List<Integer> moonPhases,
        Set<ResourceLocation> traitsAllOf,
        Set<ResourceLocation> traitsAnyOf,
        Set<ResourceLocation> traitsNoneOf
) {
    public enum TimeOfDay { ANY, DAY, NIGHT }

    public boolean test(Mob mob) {
        Level level = mob.level();
        if (notEmpty(dimensions) && !dimensions.contains(level.dimension().location())) {
            return false;
        }
        if (difficulties != null && !difficulties.isEmpty()
                && !difficulties.contains(level.getDifficulty())) {
            return false;
        }
        // Fixed-time dimensions (Nether, End) report isDay() == false forever, so a "day" gate could
        // never pass there and a "night" gate would always pass — neither is what an author writing an
        // overworld day/night variant means. Skip the term entirely where there is no day/night cycle.
        if (time != null && time != TimeOfDay.ANY && !level.dimensionType().hasFixedTime()) {
            boolean day = level.isDay();
            if ((time == TimeOfDay.DAY) != day) {
                return false;
            }
        }
        if (minY != null && mob.getBlockY() < minY) {
            return false;
        }
        if (maxY != null && mob.getBlockY() > maxY) {
            return false;
        }
        if (requireStorm != null && requireStorm && !level.isThundering()) {
            return false;
        }
        if (notEmpty(moonPhases)
                && !moonPhases.contains(level.dimensionType().moonPhase(level.getDayTime()))) {
            return false;
        }
        if (requireRaid != null && requireRaid
                && (!(level instanceof ServerLevel sl) || sl.getRaidAt(mob.blockPosition()) == null)) {
            return false;
        }
        if (notEmpty(biomes) && !matchesBiome(level, mob)) {
            return false;
        }
        if (!matchesTraits(mob)) {
            return false;
        }
        return true;
    }

    /**
     * The NPC-framework gate. Asking the adapters costs a map lookup and a few reflective reads, so it
     * runs last, after every cheap world term has had its chance to reject the mob.
     */
    private boolean matchesTraits(Mob mob) {
        if (!notEmpty(traitsAllOf) && !notEmpty(traitsAnyOf) && !notEmpty(traitsNoneOf)) {
            return true;
        }
        Set<ResourceLocation> traits = NpcAdapters.resolve(mob).traits(mob);
        if (notEmpty(traitsAllOf) && !traits.containsAll(traitsAllOf)) {
            return false;
        }
        if (notEmpty(traitsAnyOf) && traitsAnyOf.stream().noneMatch(traits::contains)) {
            return false;
        }
        return !notEmpty(traitsNoneOf) || traitsNoneOf.stream().noneMatch(traits::contains);
    }

    private boolean matchesBiome(Level level, Mob mob) {
        Holder<Biome> holder = level.getBiome(mob.blockPosition());
        for (String b : biomes) {
            if (b.startsWith("#")) {
                ResourceLocation tagId = ResourceLocation.tryParse(b.substring(1));
                if (tagId != null && holder.is(TagKey.create(Registries.BIOME, tagId))) {
                    return true;
                }
            } else {
                ResourceLocation id = ResourceLocation.tryParse(b);
                if (id != null && holder.is(id)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean notEmpty(List<?> list) {
        return list != null && !list.isEmpty();
    }

    private static boolean notEmpty(Set<?> set) {
        return set != null && !set.isEmpty();
    }

    /**
     * Positive role scope per §11: true when {@code npc_traits} requires a role predicate via
     * {@code all_of} (containing at least one {@code magicnpcs:role/*} id) OR a non-empty
     * {@code any_of} made exclusively of {@code magicnpcs:role/*} ids. A negative {@code none_of}
     * predicate never grants scope permission.
     */
    public boolean hasPositiveRoleScope() {
        if (notEmpty(traitsAllOf)) {
            for (ResourceLocation id : traitsAllOf) {
                if (isRoleTraitId(id)) {
                    return true;
                }
            }
        }
        if (notEmpty(traitsAnyOf)) {
            boolean allRoles = true;
            for (ResourceLocation id : traitsAnyOf) {
                if (!isRoleTraitId(id)) {
                    allRoles = false;
                    break;
                }
            }
            if (allRoles) {
                return true;
            }
        }
        return false;
    }

    public static boolean isRoleTraitId(ResourceLocation id) {
        return id != null
                && "magicnpcs".equals(id.getNamespace())
                && id.getPath().startsWith("role/");
    }

    /** True when this conditions block checks dynamic world/environmental state that can change over time. */
    public boolean hasDynamicWorldTerms() {
        return (time != null && time != TimeOfDay.ANY)
                || Boolean.TRUE.equals(requireRaid)
                || Boolean.TRUE.equals(requireStorm)
                || notEmpty(moonPhases)
                || notEmpty(biomes)
                || minY != null
                || maxY != null;
    }
}
