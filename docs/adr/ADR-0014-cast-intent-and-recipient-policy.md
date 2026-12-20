# ADR-0014: Cast Intent Separation, Reviewed Recipient Policy, and Unified Coordinator

## Context
Prior versions passed the mob's hostile combat target into support cast requests, used inconsistent
validation rules between AI and detached/scripted drivers, and risked clobbering foreign Iron's
`AdditionalCastData` or firing `Started` before committing cooldowns.

## Decision
1. **Explicit `CastIntent` (`ATTACK`, `SELF`, `ALLY`, `SELF_AREA`)**: `CastRequest` strictly separates
   actual recipient identity from optional `hostileContext`. `SELF` and `SELF_AREA` requests always
   carry a `null` session recipient and `null` public event target.
2. **Reviewed `RecipientPolicy` table**: Classifies all 18 Iron's support spell IDs explicitly and
   never turns an unreviewed or hazard support spell into an attack.
3. **Single 6-phase `CastCoordinator`**: AI (`NpcSpellAttackGoal`), detached scripts
   (`DetachedCastDriver`), Easy NPC actions, and CustomNPCs scripts share one admission order:
   `Decide → Reserve (ActionLease) → PreEvent → Recheck → Prepare/Verify TargetEntityCastData →
   Accept (mana debit + deadlines) → Started → Advance (live safety recheck) → Finish`.
