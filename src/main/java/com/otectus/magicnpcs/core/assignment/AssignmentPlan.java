package com.otectus.magicnpcs.core.assignment;

import com.otectus.magicnpcs.core.loadout.LoadoutEntry;
import com.otectus.magicnpcs.core.loadout.LoadoutPhase;
import com.otectus.magicnpcs.core.loadout.NativeAttackPolicy;
import com.otectus.magicnpcs.core.loadout.SpellcasterLoadout;
import net.minecraft.resources.ResourceLocation;

import java.util.List;
import java.util.Objects;

/**
 * Immutable canonical assignment plan for one actor (R02).
 *
 * <p>Produced identically by Inspect, {@code /magicnpcs why}, Tome previews, {@code applySchool},
 * and {@code CasterReconciler.reconcile}. Contains full canonical values so semantic equality never
 * relies on a hash or catalog generation alone.
 */
public record AssignmentPlan(
        SourceKind sourceKind,
        SpellcasterLoadout loadout,
        ResourceLocation schoolId,
        ResourceLocation sourceId,
        ResourceLocation roleId,
        ResourceLocation activeLessonId,
        int goalPriority,
        boolean usesLookFlag,
        boolean allowMovementGoal,
        boolean allowSelfDefenseGoal,
        boolean suppressNativeAttack,
        double desiredMaxMana,
        double desiredManaRegen,
        List<EffectiveSpellSignature> effectiveSpells,
        List<ResourceLocation> baseSampledPicks,
        String canonicalFingerprint
) {

    public enum SourceKind {
        NONE,
        MANUAL_STOP,
        MANUAL_SCHOOL,
        EXPLICIT_LOADOUT,
        RESIDENT_ROLE,
        AUTO_SCHOOL
    }

    /** Canonical signature of one resolved castable spell entry (used for true semantic equality). */
    public record EffectiveSpellSignature(
            ResourceLocation canonicalSpellId,
            int level,
            int weight,
            double minRange,
            double maxRange,
            double safetyRadius,
            LoadoutEntry.Role role,
            String recipientMode,
            String capabilityVerdict,
            Integer cooldownTicks,
            Double cooldownMultiplier,
            Integer castTimeTicks,
            Double castTimeMultiplier,
            Integer windupTicks,
            boolean requireHeldItem,
            List<String> requiredItems,
            LoadoutEntry.HandRequirement requiredHand,
            String conditionSignature,
            Double castChance,
            String phase
    ) {
        public EffectiveSpellSignature(
                ResourceLocation canonicalSpellId,
                int level,
                int weight,
                double minRange,
                double maxRange,
                double safetyRadius,
                LoadoutEntry.Role role,
                String recipientMode,
                String capabilityVerdict,
                Integer cooldownTicks,
                Double cooldownMultiplier,
                Integer castTimeTicks,
                Double castTimeMultiplier,
                Integer windupTicks,
                boolean requireHeldItem,
                List<String> requiredItems,
                LoadoutEntry.HandRequirement requiredHand,
                String conditionSignature
        ) {
            this(canonicalSpellId, level, weight, minRange, maxRange, safetyRadius, role, recipientMode,
                    capabilityVerdict, cooldownTicks, cooldownMultiplier, castTimeTicks, castTimeMultiplier,
                    windupTicks, requireHeldItem, requiredItems, requiredHand, conditionSignature, null, null);
        }
    }

    public AssignmentPlan {
        effectiveSpells = effectiveSpells == null ? List.of() : List.copyOf(effectiveSpells);
        baseSampledPicks = baseSampledPicks == null ? List.of() : List.copyOf(baseSampledPicks);
    }

    public boolean hasActiveCasting() {
        return loadout != null && !effectiveSpells.isEmpty() && sourceKind != SourceKind.NONE
                && sourceKind != SourceKind.MANUAL_STOP;
    }

    /**
     * Full canonical semantic equality over effective state (§7 R02).
     * Intentionally ignores catalog generation numbers so an unchanged reload is a strict no-op.
     */
    public boolean semanticallyEquals(AssignmentPlan other) {
        if (this == other) {
            return true;
        }
        if (other == null) {
            return false;
        }
        return sourceKind == other.sourceKind
                && goalPriority == other.goalPriority
                && usesLookFlag == other.usesLookFlag
                && allowMovementGoal == other.allowMovementGoal
                && allowSelfDefenseGoal == other.allowSelfDefenseGoal
                && suppressNativeAttack == other.suppressNativeAttack
                && Double.compare(desiredMaxMana, other.desiredMaxMana) == 0
                && Double.compare(desiredManaRegen, other.desiredManaRegen) == 0
                && Objects.equals(schoolId, other.schoolId)
                && Objects.equals(sourceId, other.sourceId)
                && Objects.equals(roleId, other.roleId)
                && Objects.equals(activeLessonId, other.activeLessonId)
                && Objects.equals(effectiveSpells, other.effectiveSpells)
                && Objects.equals(
                        loadout == null ? null : loadout.equipment(),
                        other.loadout == null ? null : other.loadout.equipment())
                && Objects.equals(
                        loadout == null ? NativeAttackPolicy.COEXIST : loadout.nativeAttack(),
                        other.loadout == null ? NativeAttackPolicy.COEXIST : other.loadout.nativeAttack())
                && Objects.equals(
                        loadout == null ? null : loadout.globalCastCooldownTicks(),
                        other.loadout == null ? null : other.loadout.globalCastCooldownTicks())
                && Objects.equals(
                        loadout == null ? List.of() : loadout.phases(),
                        other.loadout == null ? List.of() : other.loadout.phases());
    }

    public static AssignmentPlan inactive(SourceKind kind, ResourceLocation schoolId,
                                          ResourceLocation roleId, ResourceLocation activeLessonId) {
        return new AssignmentPlan(kind, null, schoolId, null, roleId, activeLessonId,
                2, false, false, false, false, 0.0, 0.0, List.of(), List.of(),
                "inactive:" + kind + ":" + schoolId + ":" + roleId + ":" + activeLessonId);
    }

    public static String computeFingerprint(SourceKind sourceKind,
                                            ResourceLocation schoolId,
                                            ResourceLocation sourceId,
                                            ResourceLocation roleId,
                                            ResourceLocation activeLessonId,
                                            int goalPriority,
                                            boolean usesLookFlag,
                                            boolean allowMovementGoal,
                                            boolean allowSelfDefenseGoal,
                                            boolean suppressNativeAttack,
                                            double desiredMaxMana,
                                            double desiredManaRegen,
                                            List<EffectiveSpellSignature> effectiveSpells) {
        return computeFingerprint(sourceKind, schoolId, sourceId, roleId, activeLessonId,
                goalPriority, usesLookFlag, allowMovementGoal, allowSelfDefenseGoal, suppressNativeAttack,
                desiredMaxMana, desiredManaRegen, effectiveSpells, null, List.of());
    }

    public static String computeFingerprint(SourceKind sourceKind,
                                            ResourceLocation schoolId,
                                            ResourceLocation sourceId,
                                            ResourceLocation roleId,
                                            ResourceLocation activeLessonId,
                                            int goalPriority,
                                            boolean usesLookFlag,
                                            boolean allowMovementGoal,
                                            boolean allowSelfDefenseGoal,
                                            boolean suppressNativeAttack,
                                            double desiredMaxMana,
                                            double desiredManaRegen,
                                            List<EffectiveSpellSignature> effectiveSpells,
                                            Integer globalCastCooldownTicks,
                                            List<LoadoutPhase> phases) {
        StringBuilder sb = new StringBuilder(256);
        sb.append(sourceKind).append('|').append(schoolId).append('|').append(sourceId)
                .append('|').append(roleId).append('|').append(activeLessonId)
                .append('|').append(goalPriority).append('|').append(usesLookFlag)
                .append('|').append(allowMovementGoal).append('|').append(allowSelfDefenseGoal)
                .append('|').append(suppressNativeAttack)
                .append('|').append(Double.doubleToLongBits(desiredMaxMana))
                .append('|').append(Double.doubleToLongBits(desiredManaRegen))
                .append('|').append(globalCastCooldownTicks)
                .append('|').append(phases == null ? List.of() : phases)
                .append('|');
        for (EffectiveSpellSignature s : effectiveSpells) {
            sb.append(s).append(';');
        }
        return sb.toString();
    }
}
