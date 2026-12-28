package com.otectus.magicnpcs.core.training;

import net.minecraft.resources.ResourceLocation;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Immutable data-driven field lesson record loaded from {@code data/<ns>/field_lessons/<path>.json}
 * (§6 R07, §11 R09).
 */
public record LessonDefinition(
        ResourceLocation id,
        boolean enabled,
        LessonAction action,
        ResourceLocation spell,
        String titleKey,
        String descriptionKey,
        ResourceLocation icon,
        double minRange,
        double range,
        Double threshold,
        int cooldown,
        Integer amount,
        Integer windup,
        Double safetyRadius,
        boolean starting
) {
    public boolean isMagical() { return action.isMagical(); }
    public boolean isPractical() { return action.isPractical(); }

    /** Effective safety floor: always respects the shipped minimum safety floor (§11 R09). */
    public double effectiveSafetyRadius() {
        double shipped = action.defaultSafetyRadius() == null ? 0.0D : action.defaultSafetyRadius();
        double configured = safetyRadius == null ? shipped : safetyRadius;
        return Math.max(shipped, configured);
    }

    /** Effective wind-up ticks for offensive shots (never below 0). */
    public int effectiveWindup() {
        if (windup != null) {
            return Math.max(0, windup);
        }
        return action.defaultWindup() != null ? action.defaultWindup() : 0;
    }

    /** Effective healing amount for dress_wounds (1..6, default 4). */
    public int effectiveAmount() {
        if (amount != null) {
            return Math.max(1, Math.min(6, amount));
        }
        return action.defaultAmount() != null ? action.defaultAmount() : 4;
    }

    /** Effective HP threshold in (0, 1] when applicable. */
    public double effectiveThreshold() {
        if (threshold != null) {
            return threshold;
        }
        return action.defaultThreshold() != null ? action.defaultThreshold() : 0.5D;
    }

    /** Complete tombstone record for {@code {"format":1,"enabled":false}} (§11 R09). */
    public static LessonDefinition tombstone(ResourceLocation id) {
        return new LessonDefinition(id, false, LessonAction.DRESS_WOUNDS, null,
                "", "", ResourceLocation.fromNamespaceAndPath("magicnpcs", "textures/gui/tome/teach.png"),
                0.0D, 0.0D, null, 20, null, null, null, false);
    }

    /** All eight shipped lessons with exact §6 & §11 defaults (used by datagen and offline tests). */
    public static Map<ResourceLocation, LessonDefinition> builtInDefaults() {
        Map<ResourceLocation, LessonDefinition> out = new LinkedHashMap<>();
        for (LessonAction action : LessonAction.values()) {
            ResourceLocation id = action.builtInLessonId();
            String path = action.actionId();
            out.put(id, new LessonDefinition(
                    id,
                    true,
                    action,
                    action.defaultSpell(),
                    "lesson.magicnpcs." + path + ".title",
                    "lesson.magicnpcs." + path + ".description",
                    ResourceLocation.fromNamespaceAndPath("magicnpcs", "textures/gui/lessons/" + path + ".png"),
                    action.defaultMinRange(),
                    action.defaultRange(),
                    action.defaultThreshold(),
                    action.defaultCooldown(),
                    action.defaultAmount(),
                    action.defaultWindup(),
                    action.defaultSafetyRadius(),
                    action.defaultStarting()
            ));
        }
        return Map.copyOf(out);
    }
}
