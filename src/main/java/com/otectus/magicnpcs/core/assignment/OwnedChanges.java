package com.otectus.magicnpcs.core.assignment;

import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.level.pathfinder.Path;

/**
 * Exact owned runtime deltas installed onto one {@code Mob} by Magic NPCs (R03, A04, A05).
 *
 * <p>Holding the exact goal instances, prior attribute bases, and last owned navigation {@link Path}
 * guarantees that Magic NPCs only ever removes goals it installed, never strips a foreign mod's
 * {@code HurtByTargetGoal}, only restores an attribute base if nobody else changed it, and only
 * cancels navigation paths that it created.
 */
public final class OwnedChanges {

    private Goal ownedCastGoal;
    private Goal ownedMovementGoal;
    private Goal ownedSelfDefenseGoal;
    private int expectedPriority = 2;
    private boolean expectedMovementGoal;
    private boolean expectedSelfDefenseGoal;

    private Double priorMaxManaBase;
    private Double appliedMaxManaBase;
    private Double priorManaRegenBase;
    private Double appliedManaRegenBase;
    private boolean foreignMaxManaConflict;
    private boolean foreignManaRegenConflict;

    private Path lastOwnedPath;
    private AssignmentPlan installedPlan;
    private int entityIdentityHash;
    private boolean transactionActive;

    public Goal ownedCastGoal() { return ownedCastGoal; }
    public void setOwnedCastGoal(Goal goal, int priority) {
        this.ownedCastGoal = goal;
        this.expectedPriority = priority;
    }

    public Goal ownedMovementGoal() { return ownedMovementGoal; }
    public void setOwnedMovementGoal(Goal goal, boolean expected) {
        this.ownedMovementGoal = goal;
        this.expectedMovementGoal = expected;
    }

    public Goal ownedSelfDefenseGoal() { return ownedSelfDefenseGoal; }
    public void setOwnedSelfDefenseGoal(Goal goal, boolean expected) {
        this.ownedSelfDefenseGoal = goal;
        this.expectedSelfDefenseGoal = expected;
    }

    public int expectedPriority() { return expectedPriority; }
    public boolean expectedMovementGoal() { return expectedMovementGoal; }
    public boolean expectedSelfDefenseGoal() { return expectedSelfDefenseGoal; }

    public Double priorMaxManaBase() { return priorMaxManaBase; }
    public Double appliedMaxManaBase() { return appliedMaxManaBase; }
    public boolean foreignMaxManaConflict() { return foreignMaxManaConflict; }

    public Double priorManaRegenBase() { return priorManaRegenBase; }
    public Double appliedManaRegenBase() { return appliedManaRegenBase; }
    public boolean foreignManaRegenConflict() { return foreignManaRegenConflict; }

    /**
     * Record an owned write to MAX_MANA base. Captures {@code currentBeforeWrite} once on first
     * managed write, and detects if a foreign owner overwrote our last applied base.
     *
     * @return true if Magic NPCs is permitted to write the base; false if a foreign conflict suspended writes
     */
    public boolean tryClaimMaxManaWrite(double currentBase, double newBase) {
        if (foreignMaxManaConflict) {
            return false;
        }
        if (appliedMaxManaBase != null && Math.abs(currentBase - appliedMaxManaBase) > 0.5D) {
            foreignMaxManaConflict = true;
            return false;
        }
        if (priorMaxManaBase == null) {
            priorMaxManaBase = currentBase;
        }
        appliedMaxManaBase = newBase;
        return true;
    }

    /** Record the actual post-clamp base value that Forge/AttributeFix kept after {@code setBaseValue}. */
    public void recordActualMaxManaBase(double actualAfterSet) {
        this.appliedMaxManaBase = actualAfterSet;
    }

    /** Same ownership guard for MANA_REGEN base. */
    public boolean tryClaimManaRegenWrite(double currentBase, double newBase) {
        if (foreignManaRegenConflict) {
            return false;
        }
        if (appliedManaRegenBase != null && Math.abs(currentBase - appliedManaRegenBase) > 0.05D) {
            foreignManaRegenConflict = true;
            return false;
        }
        if (priorManaRegenBase == null) {
            priorManaRegenBase = currentBase;
        }
        appliedManaRegenBase = newBase;
        return true;
    }

    public void recordActualManaRegenBase(double actualAfterSet) {
        this.appliedManaRegenBase = actualAfterSet;
    }

    /** Clear foreign attribute conflict after fresh explicit authorization (e.g. manual assignment). */
    public void resetForeignAttributeConflicts() {
        this.foreignMaxManaConflict = false;
        this.foreignManaRegenConflict = false;
        this.appliedMaxManaBase = null;
        this.appliedManaRegenBase = null;
    }

    /**
     * @return prior MAX_MANA base to restore on relinquish if current base still matches what we wrote,
     *         otherwise {@code null} (leaving a foreign owner's value untouched).
     */
    public Double consumeMaxManaRestoreIfUnchanged(double currentBase) {
        Double restore = null;
        if (priorMaxManaBase != null && appliedMaxManaBase != null
                && !foreignMaxManaConflict
                && Math.abs(currentBase - appliedMaxManaBase) <= 0.5D) {
            restore = priorMaxManaBase;
        }
        priorMaxManaBase = null;
        appliedMaxManaBase = null;
        foreignMaxManaConflict = false;
        return restore;
    }

    public Double consumeManaRegenRestoreIfUnchanged(double currentBase) {
        Double restore = null;
        if (priorManaRegenBase != null && appliedManaRegenBase != null
                && !foreignManaRegenConflict
                && Math.abs(currentBase - appliedManaRegenBase) <= 0.05D) {
            restore = priorManaRegenBase;
        }
        priorManaRegenBase = null;
        appliedManaRegenBase = null;
        foreignManaRegenConflict = false;
        return restore;
    }

    public Path lastOwnedPath() { return lastOwnedPath; }
    public void setLastOwnedPath(Path path) { this.lastOwnedPath = path; }

    public AssignmentPlan installedPlan() { return installedPlan; }
    public void setInstalledPlan(AssignmentPlan plan) { this.installedPlan = plan; }

    public int entityIdentityHash() { return entityIdentityHash; }
    public void setEntityIdentityHash(int hash) { this.entityIdentityHash = hash; }

    public boolean tryBeginTransaction() {
        if (transactionActive) {
            return false;
        }
        transactionActive = true;
        return true;
    }

    public void endTransaction() {
        transactionActive = false;
    }

    public void clearGoalReferences() {
        ownedCastGoal = null;
        ownedMovementGoal = null;
        ownedSelfDefenseGoal = null;
        expectedMovementGoal = false;
        expectedSelfDefenseGoal = false;
        lastOwnedPath = null;
    }
}
