# Casting and combat mechanics

This page explains how Magic NPCs selects spells, manages mana and cooldowns, telegraphs attacks, prevents friendly fire, and positions pure-caster mobs.

## Precedence: how a mob gets its spells

Whenever a mob spawns, loads into a chunk, reloads via `/reload` or `/magicnpcs reconcile`, changes profession, or has its school changed, Magic NPCs reconciles its state in this order:

1. **Master switch** (`general.enableSpellcasting`) — if `false`, every casting goal is removed.
2. **NPC framework eligibility** — if the mob belongs to an unsupported or disabled NPC framework build (such as an unpinned CustomNPCs build), Magic NPCs leaves it unmanaged.
3. **Manual assignment (`MANUAL_DISABLED` / `MANUAL_SCHOOL`)** — a school set or cleared with `/magicnpcs school` or the **School Tome** outranks every datapack loadout and survives reloads. If a manually assigned school currently yields no usable spells under your config filters, the NPC does not cast (it never silently falls back to a loadout).
4. **Explicit datapack or built-in loadout** — matching `entity_type` (and optional `profession`), passing `[compat]` toggles, `general.disabledEntityTypes`, `[builtinLoadouts]`, `conditions`, and the once-per-mob `caster_chance` roll.
5. **Automatic magic school (`AUTO`)** — if no explicit loadout matched (or its world conditions did not hold), eligible Recruits, Villagers, Easy NPCs, or CustomNPCs may roll a school according to `[schools]`. If a loadout was deliberately disabled (`disabledEntityTypes`, `[compat]` off, or `"enabled": false`), school fallback does **not** occur.

Reconciliation preserves a mob's current mana and active spell cooldowns whenever the resolved loadout has not changed.

## Spell lifecycle and timing

Magic NPCs runs Iron's Spells 'n Spellbooks' real cast lifecycle rather than firing raw spell effects:

```text
decision cadence  →  windup (telegraph + track target)  →  snap aim  →  Iron's cast / channel  →  effect
```

1. **Decision cadence** — While in combat, the casting goal evaluates every `balance.decisionIntervalTicks` ticks (default `10`, 0.5 seconds). Out of combat, it checks every `balance.supportOutOfCombatIntervalTicks` ticks (default `100`, 5 seconds). When an idle caster acquires a target, its next decision is pulled forward to the combat cadence immediately.
2. **Cast chance (hesitation)** — After choosing an eligible spell by relative `weight`, the caster rolls `cast_chance` (default `balance.castChance = 1.0`). If it hesitates, it waits until the next decision interval.
3. **Wind-up (`windup`)** — For `attack` spells, the caster tracks its target for `windup` ticks (default `targeting.castWindupTicks = 6`), re-checking line of sight and range each tick. `support` spells skip attack wind-up.
4. **Aim snap and pre-cast** — Immediately before Iron's pre-cast check runs, Magic NPCs snaps the caster's yaw and pitch toward the target's eyes so raycast and projectile spells aim accurately even when `windup` is `0`.
5. **Iron's cast lifecycle** — Magic NPCs calls `initiateCast`, `onServerPreCast`, per-tick `onServerCastTick` (keeping the caster facing its target during channels), `onCast`, and `onServerCastComplete` (or `onServerCastCancelled` if interrupted by death, target loss, dialog open, or event veto).
6. **Native cast duration (`cast_time` / `cast_time_multiplier`)** — `LONG` and `CONTINUOUS` spells run for Iron's effective cast time unless overridden per spell in the loadout (`cast_time` absolute ticks or `cast_time_multiplier`). `INSTANT` and `NONE` spells resolve immediately and ignore `cast_time` overrides.

### Mana and cooldowns

- **Acceptance charges cost once.** Mana is spent and the cooldown begins only when Iron's accepts the cast. Refused or pre-event-cancelled casts cost nothing.
- **Ticks = real game ticks.** 20 ticks = 1 second. Cooldown resolution priority is:
  1. Per-spell explicit `cooldown` (ticks)
  2. Otherwise `base_spell_cooldown * per_spell_cooldown_multiplier` (or `balance.cooldownMultiplier`)
  3. Always clamped to at least `balance.minCooldownTicks` (default `20`).
- **Mana regeneration** ticks on Iron's `MANA_REGEN_TICKS` cadence using Iron's `MAX_MANA` and `MANA_REGEN` attributes scaled by `balance.regenMultiplier`.

## Difficulty and progression scaling

### World difficulty

- **Peaceful** — When `balance.peacefulDisablesCasting` is `true` (default), NPCs do not cast while the world difficulty is Peaceful.
- **Mana pool scaling** — When `balance.difficultyScaling` is `true` (default), max mana is multiplied by:
  - Easy: `0.85x`
  - Normal: `1.0x`
  - Hard: `1.2x`

### Progression rank scaling

For progression NPCs (**Villager Recruits** XP level, **Easy NPC** experience level):

- **Max mana** increases by `1 + level * manaPerLevel` (default `+10%` per rank for Recruits, `+2%` per level for Easy NPC).
- **Spell level** increases above the loadout's `level` floor by `floor(rank * balance.rankLevelPerRank)` (default `0.25`, i.e., +1 spell level every 4 ranks), capped by `balance.rankLevelMaxBonus` (default `+2`) and each spell's own Iron's maximum level. Set `rankLevelPerRank = 0` to keep rank scaling mana-only.

## Attack vs. support spells (out-of-combat healing)

Every spell in a loadout has a `role`:

![Allied Recruit caster unleashing lightning bolts and fireballs against a hostile Husk in daylight](/screenshots/docs/magic-npcs/live-caster-spell-combat.webp "Configured casters dynamically weave Iron's Spells offense and support magic in live combat.")

- **`attack`** (default) — Never cast without a living hostile target. Checked against `min_range`, `max_range`, line of sight, adapter target rules, and friendly-fire clearance.
- **`support`** — Self-cast heals and defensive buffs. Range checks do not apply. Support spells fire both in combat and **out of combat** (when `balance.supportOutOfCombat = true`), provided the caster's health fraction is below `balance.supportHealthThreshold` (default `0.5`, i.e. 50% HP) or an attached reactive `condition` is satisfied. An out-of-combat `condition` without a self-health gate (`self_hp_below` or `when_recently_hurt`) still requires the caster to be hurt so idle NPCs do not loop self-buffs forever.

## Combat telegraphs

When `feedback.telegraphs = true` (default), attack casts with a wind-up or `LONG` cast duration spawn server-side vanilla cues visible to all tracking clients:

- **Particles** — `DustParticleOptions` tinted to the spell's Iron's school colour when `feedback.schoolParticles = true`, or vanilla `WITCH` particles when `false`. Particle count and spread scale with the spell's danger tier (`0`–`4`, derived from rarity and `safety_radius`).
- **Outline glow** — When `feedback.telegraphGlow = true` (default `false`), the caster briefly glows during wind-up (tracked with scoreboard tag `magicnpcs.telegraph` so pre-existing glows are never cleared and stranded glows are cleaned up on chunk join).
- **Sound** — Plays the spell's cast sound at `feedback.telegraphVolume` (default `0.5`) under the `HOSTILE` sound category for `Enemy` mobs or `NEUTRAL` for non-enemy casters (such as Recruits and Villagers).
- **Threshold** — Set `feedback.minDangerTier` (`0`–`4`) to telegraph only high-danger spells. Out-of-combat support heals are never telegraphed.

## Line of sight and friendly-fire protection

When `targeting.requireLineOfSight = true`, attack spells check unobstructed line of sight to the target. When `balance.friendlyFireCheck = true`, Magic NPCs checks all protected entities against the spell's `safety_radius` using its reviewed danger geometry:

| Spell capability | Friendly-fire geometry |
|---|---|
| `DIRECT`, `TARGET_ENTITY`, `SUMMON`, `ADDON_DEFAULT` | `CORRIDOR` — exact 3D segment-to-bounding-box distance from caster eyes to target eyes |
| `TARGET_AREA` | `TARGET_BLAST` — sphere of `safety_radius` around the target's eyes |
| `GROUND_AOE_FORWARD` | `CASTER_AOE` — sphere of `safety_radius` around the caster's eyes |

Who counts as protected:

- **Adapter allies** — Owners, same-owner siblings, same-faction NPCs, and friendly recruits as defined by the active adapters (`RecruitsAdapter`, `EasyNpcAdapter`, `CustomNpcsAdapter`, `OwnableTeamAdapter`, `RaidAllyAdapter`).
- **Protected bystanders** (`targeting.protectBystanders = true`) — Villagers (`AbstractVillager`, covering vanilla, MCA Reborn, More Villagers, and VillagersPlus), Iron Golems (`IronGolem`), and tamed animals (`TamableAnimal`).
- **Players** (`targeting.protectBystanderPlayers = false` by default) — Spectators and Creative-mode players are never treated as bystanders; the caster's own target is never protected.
- **Sitting pets** (`targeting.sittingPetsMayCast = false`) — Vanilla `TamableAnimal` companions ordered to sit cannot cast either attack or support spells.

## Native attack AI and caster movement

By default, Magic NPCs' casting goal declares **no** `GoalSelector` control flags (`general.castingGoalUsesLookFlag = false`), allowing mobs with existing ranged AI (witches, bow skeletons) to keep their native attacks while casting spells.

Per loadout, `"native_attack"` selects one of three policies:

| Policy | Behaviour |
|---|---|
| `"coexist"` *(default)* | Cast alongside the mob's own attack goals. |
| `"yield"` | Cast only when none of the mob's recognized native attack goals are currently running. |
| `"suppress"` | Reversibly wrap and hold the mob's native attack goals inert (matched by `general.suppressibleAttackGoals` and `general.attackGoalNamePatterns`), converting it into a pure caster. Originals are restored intact if the loadout changes or is removed. |

### Caster repositioning

When `"native_attack": "suppress"` is active and `balance.casterMovement = true` (default), a companion `CasterMovementGoal` keeps the caster inside the optimal range band of its `attack` spells:

- **Preferred band** — Computed from the widest `min_range` and narrowest `max_range` across the mob's usable `attack` spells (falling back to the widest single spell range if intervals do not overlap).
- **Movement** — Advances if farther than `max_range`, retreats to reachable open ground if closer than `min_range`, and stops while inside the band or while channelling a spell so aim is preserved.
- **Respecting mod commands** — Never overrides another running goal holding the `MOVE` flag, and clamps destinations to the active adapter's `MovementPolicy` (`FREE`, `ANCHORED` leash, or `PINNED`).

## Reactive per-spell conditions

Individual spell entries can include a `"condition"` object to restrict when that spell is eligible:

- `self_hp_below` — caster's HP fraction is below this threshold (`0.0`–`1.0`).
- `target_hp_below` — target's HP fraction is below this threshold (`attack` spells only).
- `enemies_within` + `enemies_radius` — at least `N` plausible enemies within `enemies_radius` blocks (default `8.0`).
- `when_recently_hurt` + `recent_damage_window` — caster took mob damage within the last `N` ticks (default `60`, clamped to vanilla's `100`-tick memory limit).

When `reactive.matchedConditionWeightBonus` is above `1.0`, spells whose condition currently passes receive that selection-weight multiplier. Set `reactive.enabled = false` to ignore all per-spell conditions globally.
