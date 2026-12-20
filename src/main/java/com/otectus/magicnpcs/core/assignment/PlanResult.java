package com.otectus.magicnpcs.core.assignment;

import com.otectus.magicnpcs.core.caster.ReconcileResult;

import java.util.List;

/**
 * Immutable result of planning an actor's assignment (preview or reconcile), carrying the computed
 * {@link AssignmentPlan}, the exact reason code/detail if inactive or blocked, and human-readable
 * proposed changes with zero side effects published (R02).
 */
public record PlanResult(
        AssignmentPlan plan,
        ReconcileResult.ReasonCode reason,
        String detail,
        boolean fieldCareEligible,
        List<String> proposedChanges
) {
    public PlanResult {
        proposedChanges = proposedChanges == null ? List.of() : List.copyOf(proposedChanges);
    }

    public boolean hasActiveCasting() {
        return plan != null && plan.hasActiveCasting();
    }

    public static PlanResult active(AssignmentPlan plan, boolean fieldCareEligible, List<String> changes) {
        return new PlanResult(plan, ReconcileResult.ReasonCode.OK, null, fieldCareEligible, changes);
    }

    public static PlanResult inactive(AssignmentPlan plan, ReconcileResult.ReasonCode reason,
                                      String detail, boolean fieldCareEligible) {
        return new PlanResult(plan, reason, detail, fieldCareEligible, List.of());
    }
}
