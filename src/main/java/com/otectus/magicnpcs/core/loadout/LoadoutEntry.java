package com.otectus.magicnpcs.core.loadout;

import com.otectus.magicnpcs.core.caster.CastIntent;
import net.minecraft.resources.ResourceLocation;

import java.util.List;
import java.util.Locale;

/**
 * One spell a spellcasting NPC may use, from a datapack loadout or resident profile. Iron's-free:
 * {@link #spell()} is a registry id resolved to an Iron's {@code AbstractSpell} on the integration
 * side at goal construction.
 */
public record LoadoutEntry(
        ResourceLocation spell,
        int level,
        int weight,
        double minRange,
        double maxRange,
        double safetyRadius,
        Role role,
        Double castChance,
        Integer cooldownTicks,
        Double cooldownMultiplier,
        Integer castTimeTicks,
        Double castTimeMultiplier,
        Integer windupTicks,
        CastCondition condition,
        boolean requireHeldItem,
        List<String> requiredItems,
        HandRequirement requiredHand,
        CastIntent recipient,
        Double recipientHealthAtMost,
        Double allyRadius,
        ResidentTrigger residentTrigger,
        Double selfThreshold,
        String phase
) {
    public enum Role { ATTACK, SUPPORT }

    /** Special trigger modes valid only on {@code resident_roles} spell entries (§8 R11, §11 R09). */
    public enum ResidentTrigger {
        ORDINARY("ordinary"),
        INJURED_RECENTLY("injured_recently"),
        WOUNDED_SELF("wounded_self");

        private final String json;

        ResidentTrigger(String json) {
            this.json = json;
        }

        public String jsonValue() {
            return json;
        }

        public static ResidentTrigger parse(String raw) {
            if (raw == null) {
                throw new IllegalArgumentException("trigger must be 'ordinary', 'injured_recently', or 'wounded_self'");
            }
            String norm = raw.trim().toLowerCase(Locale.ROOT);
            for (ResidentTrigger t : values()) {
                if (t.json.equals(norm) || t.name().equalsIgnoreCase(norm)) {
                    return t;
                }
            }
            throw new IllegalArgumentException(
                    "trigger must be 'ordinary', 'injured_recently', or 'wounded_self', got '" + raw + "'");
        }
    }

    /** Which hand must satisfy {@link #requireHeldItem()}. */
    public enum HandRequirement {
        MAIN("main"), OFF("off"), EITHER("either");

        private final String json;

        HandRequirement(String json) {
            this.json = json;
        }

        public String jsonValue() {
            return json;
        }

        /** @throws IllegalArgumentException with an actionable message on an unknown value */
        public static HandRequirement parse(String raw) {
            for (HandRequirement h : values()) {
                if (h.json.equalsIgnoreCase(raw) || h.name().equalsIgnoreCase(raw)) {
                    return h;
                }
            }
            throw new IllegalArgumentException(
                    "required_hand must be 'main', 'off', or 'either', got '" + raw + "'");
        }
    }

    public LoadoutEntry {
        requiredItems = requiredItems == null ? List.of() : List.copyOf(requiredItems);
        requiredHand = requiredHand == null ? HandRequirement.EITHER : requiredHand;
        residentTrigger = residentTrigger == null ? ResidentTrigger.ORDINARY : residentTrigger;
        phase = (phase == null || phase.isBlank()) ? null : phase.trim();
    }

    /** 0.9.2 / 0.9.3 22-arg constructor (no phase tag). */
    public LoadoutEntry(ResourceLocation spell, int level, int weight, double minRange, double maxRange,
                        double safetyRadius, Role role, Double castChance, Integer cooldownTicks,
                        Double cooldownMultiplier, Integer castTimeTicks, Double castTimeMultiplier,
                        Integer windupTicks, CastCondition condition, boolean requireHeldItem,
                        List<String> requiredItems, HandRequirement requiredHand, CastIntent recipient,
                        Double recipientHealthAtMost, Double allyRadius, ResidentTrigger residentTrigger,
                        Double selfThreshold) {
        this(spell, level, weight, minRange, maxRange, safetyRadius, role, castChance, cooldownTicks,
                cooldownMultiplier, castTimeTicks, castTimeMultiplier, windupTicks, condition,
                requireHeldItem, requiredItems, requiredHand, recipient, recipientHealthAtMost, allyRadius,
                residentTrigger, selfThreshold, null);
    }

    /** 0.9.1 constructor — keeps existing call sites source-compatible. */
    public LoadoutEntry(ResourceLocation spell, int level, int weight, double minRange, double maxRange,
                        double safetyRadius, Role role, Double castChance, Integer cooldownTicks,
                        Double cooldownMultiplier, Integer castTimeTicks, Double castTimeMultiplier,
                        Integer windupTicks, CastCondition condition, boolean requireHeldItem,
                        List<String> requiredItems, HandRequirement requiredHand) {
        this(spell, level, weight, minRange, maxRange, safetyRadius, role, castChance, cooldownTicks,
                cooldownMultiplier, castTimeTicks, castTimeMultiplier, windupTicks, condition,
                requireHeldItem, requiredItems, requiredHand, null, null, null, ResidentTrigger.ORDINARY, null);
    }

    /** Pre-0.6.2 shape, for call sites that set tuning fields but no held-item requirement. */
    public LoadoutEntry(ResourceLocation spell, int level, int weight, double minRange, double maxRange,
                        double safetyRadius, Role role, Double castChance, Integer cooldownTicks,
                        Double cooldownMultiplier, Integer windupTicks, CastCondition condition) {
        this(spell, level, weight, minRange, maxRange, safetyRadius, role, castChance, cooldownTicks,
                cooldownMultiplier, null, null, windupTicks, condition, false, List.of(),
                HandRequirement.EITHER, null, null, null, ResidentTrigger.ORDINARY, null);
    }

    /** Back-compat minimal constructor (data generator, school spell pool). */
    public LoadoutEntry(ResourceLocation spell, int level, int weight,
                        double minRange, double maxRange, double safetyRadius, Role role) {
        this(spell, level, weight, minRange, maxRange, safetyRadius, role, null, null, null, null, null,
                null, null, false, List.of(), HandRequirement.EITHER, null, null, null,
                ResidentTrigger.ORDINARY, null);
    }

    /** Effective ally health ratio threshold (default 0.5 per §11). */
    public double effectiveRecipientHealthAtMost() {
        return recipientHealthAtMost != null ? recipientHealthAtMost : 0.5D;
    }

    /** Effective ally scan radius intersected with authored maxRange (default 8.0 per §11). */
    public double effectiveAllyRadius() {
        double base = allyRadius != null ? allyRadius : 8.0D;
        return maxRange > 0.0D ? Math.min(base, maxRange) : base;
    }

    /** Return a copy with an explicit recipient mode applied. */
    public LoadoutEntry withRecipient(CastIntent newRecipient) {
        return new LoadoutEntry(spell, level, weight, minRange, maxRange, safetyRadius, role,
                castChance, cooldownTicks, cooldownMultiplier, castTimeTicks, castTimeMultiplier,
                windupTicks, condition, requireHeldItem, requiredItems, requiredHand,
                newRecipient, recipientHealthAtMost, allyRadius, residentTrigger, selfThreshold, phase);
    }

    /** Return a copy bound to a declarative encounter phase id. */
    public LoadoutEntry withPhase(String newPhase) {
        return new LoadoutEntry(spell, level, weight, minRange, maxRange, safetyRadius, role,
                castChance, cooldownTicks, cooldownMultiplier, castTimeTicks, castTimeMultiplier,
                windupTicks, condition, requireHeldItem, requiredItems, requiredHand,
                recipient, recipientHealthAtMost, allyRadius, residentTrigger, selfThreshold, newPhase);
    }
}
