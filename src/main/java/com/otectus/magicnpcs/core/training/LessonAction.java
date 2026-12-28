package com.otectus.magicnpcs.core.training;

import com.otectus.magicnpcs.core.caster.CastIntent;
import net.minecraft.resources.ResourceLocation;

import java.util.Locale;

/**
 * Finite set of the eight shipped field lesson actions (§6 R07, §11 R09).
 *
 * <p>No arbitrary commands, reflection class names, scripts, or client formulas: every lesson JSON
 * selects one action from this enum and tunes only its permitted parameters within safe bounds.
 */
public enum LessonAction {
    DRESS_WOUNDS(
            "dress_wounds", false, null, CastIntent.ALLY,
            0.0D, 4.0D, 0.50D, 600, 4, null, null, true),
    PUT_OUT_FLAMES(
            "put_out_flames", false, null, CastIntent.ALLY,
            0.0D, 5.0D, null, 200, null, null, null, true),
    SECOND_WIND(
            "second_wind", true, ResourceLocation.fromNamespaceAndPath("irons_spellbooks", "heal"), CastIntent.SELF,
            0.0D, 0.0D, 0.40D, 600, null, null, null, false),
    BARK_GUARD(
            "bark_guard", true, ResourceLocation.fromNamespaceAndPath("irons_spellbooks", "oakskin"), CastIntent.SELF,
            0.0D, 0.0D, 0.75D, 1800, null, null, null, false),
    HELPING_HAND(
            "helping_hand", true, ResourceLocation.fromNamespaceAndPath("irons_spellbooks", "blessing_of_life"), CastIntent.ALLY,
            2.0D, 8.0D, 0.65D, 600, null, null, null, false),
    CLEAR_SHOT(
            "clear_shot", true, ResourceLocation.fromNamespaceAndPath("irons_spellbooks", "magic_missile"), CastIntent.ATTACK,
            5.0D, 16.0D, null, 100, null, 10, 1.5D, false),
    MARK_THREAT(
            "mark_threat", true, ResourceLocation.fromNamespaceAndPath("irons_spellbooks", "guiding_bolt"), CastIntent.ATTACK,
            5.0D, 18.0D, null, 240, null, 12, 1.5D, false),
    COLD_RETREAT(
            "cold_retreat", true, ResourceLocation.fromNamespaceAndPath("irons_spellbooks", "icicle"), CastIntent.ATTACK,
            4.0D, 12.0D, 0.60D, 140, null, 8, 1.5D, false);

    private final String id;
    private final boolean magical;
    private final ResourceLocation defaultSpell;
    private final CastIntent intent;
    private final double defaultMinRange;
    private final double defaultRange;
    private final Double defaultThreshold;
    private final int defaultCooldown;
    private final Integer defaultAmount;
    private final Integer defaultWindup;
    private final Double defaultSafetyRadius;
    private final boolean defaultStarting;

    LessonAction(String id, boolean magical, ResourceLocation defaultSpell, CastIntent intent,
                 double defaultMinRange, double defaultRange, Double defaultThreshold,
                 int defaultCooldown, Integer defaultAmount, Integer defaultWindup,
                 Double defaultSafetyRadius, boolean defaultStarting) {
        this.id = id;
        this.magical = magical;
        this.defaultSpell = defaultSpell;
        this.intent = intent;
        this.defaultMinRange = defaultMinRange;
        this.defaultRange = defaultRange;
        this.defaultThreshold = defaultThreshold;
        this.defaultCooldown = defaultCooldown;
        this.defaultAmount = defaultAmount;
        this.defaultWindup = defaultWindup;
        this.defaultSafetyRadius = defaultSafetyRadius;
        this.defaultStarting = defaultStarting;
    }

    public String actionId() { return id; }
    public ResourceLocation builtInLessonId() { return ResourceLocation.fromNamespaceAndPath("magicnpcs", id); }
    public boolean isMagical() { return magical; }
    public boolean isPractical() { return !magical; }
    public ResourceLocation defaultSpell() { return defaultSpell; }
    public CastIntent intent() { return intent; }
    public boolean isSelfSpell() { return magical && intent == CastIntent.SELF; }
    public boolean isAllySpell() { return magical && intent == CastIntent.ALLY; }
    public boolean isOffensiveShot() { return magical && intent == CastIntent.ATTACK; }
    public boolean supportsRange() { return !isSelfSpell(); }
    public boolean supportsThreshold() { return defaultThreshold != null; }
    public boolean supportsAmount() { return defaultAmount != null; }
    public boolean supportsShotTuning() { return isOffensiveShot(); }

    public double defaultMinRange() { return defaultMinRange; }
    public double defaultRange() { return defaultRange; }
    public Double defaultThreshold() { return defaultThreshold; }
    public int defaultCooldown() { return defaultCooldown; }
    public Integer defaultAmount() { return defaultAmount; }
    public Integer defaultWindup() { return defaultWindup; }
    public Double defaultSafetyRadius() { return defaultSafetyRadius; }
    public boolean defaultStarting() { return defaultStarting; }

    /**
     * Allowed spell for this action under 0.9.2 reviewed allowlist (§11 R09):
     * default action-to-spell pairs are the entire reviewed allowlist.
     */
    public boolean acceptsSpell(ResourceLocation canonicalSpell) {
        if (!magical) {
            return canonicalSpell == null;
        }
        return defaultSpell != null && defaultSpell.equals(canonicalSpell);
    }

    public static LessonAction parse(String raw) {
        if (raw == null) {
            return null;
        }
        String norm = raw.trim().toLowerCase(Locale.ROOT);
        for (LessonAction a : values()) {
            if (a.id.equals(norm)) {
                return a;
            }
        }
        return null;
    }

    /** Look up the magical lesson action triggered by observing {@code canonicalSpell} with {@code intent}. */
    public static LessonAction forObservedCast(ResourceLocation canonicalSpell, CastIntent observedIntent) {
        if (canonicalSpell == null || observedIntent == null) {
            return null;
        }
        for (LessonAction a : values()) {
            if (a.magical && canonicalSpell.equals(a.defaultSpell) && a.intent == observedIntent) {
                return a;
            }
        }
        return null;
    }
}
