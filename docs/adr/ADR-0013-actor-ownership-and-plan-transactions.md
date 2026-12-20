# ADR-0013: Actor Ownership, Deterministic Plans, and Transactional Reconciliation

## Context
Through 0.9.1, school generation consumed `mob.getRandom()` on every reconcile, manual school edits
wrote NBT before validating whether a school yielded usable spells, and reconciliation cleared all
`HurtByTargetGoal` instances or stopped navigation unconditionally.

## Decision
1. **Immutable canonical plans (`AssignmentPlan`, `PlanResult`, `ResolvedPlanFactory`)**: Every
   read-only preview (Inspect, `/magicnpcs why`, Tome preview, `applySchool`) and actual commit
   evaluates the same pure planner with zero NBT/SavedData writes and zero `mob.getRandom()` draws.
2. **Stable actor-seeded sampling (`StableSampler`)**: Each actor receives a deterministic persisted
   seed (`UUID halves XOR worldSeed XOR 0x4D4E303932L`). Candidate lists are sorted canonically and
   deduplicated before weighted sampling without replacement; still-legal prior picks are retained.
3. **Exact ownership tracking (`OwnedChanges`, `OwnedSelfDefenseGoal`)**: Only tracked owned goals,
   retaliation instances, attribute bases (only when still equal to the last applied base), and exact
   owned `Path` instances are removed or restored. MCA residents never receive movement or
   retaliation goals.
4. **Semantic equality fast-path & transactional commit**: Unchanged effective plans refresh only
   catalog references in place, preserving live cast sessions, goals, mana, and cooldowns.
