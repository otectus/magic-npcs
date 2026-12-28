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

### Mana, cooldowns, and shared recovery

- **Acceptance charges cost once.** Mana is spent and cooldowns begin only when Iron's accepts the cast. Refused or pre-event-cancelled casts cost nothing.
- **Ticks = real game ticks.** 20 ticks = 1 second. Per-spell cooldown resolution priority is:
  1. Per-spell explicit `cooldown` (ticks)
  2. Otherwise `base_spell_cooldown * per_spell_cooldown_multiplier` (or active phase `cooldown_multiplier`, or `balance.cooldownMultiplier`)
  3. Always clamped to at least `balance.minCooldownTicks` (default `20`).
- **Shared per-caster recovery (`global_cast_cooldown` / `balance.globalCastCooldownTicks`).** By default (`0`), a caster with many distinct ready spells can rotate across different spells on consecutive combat decisions while honoring each spell's individual cooldown. Set `balance.globalCastCooldownTicks` in `magicnpcs-server.toml` (global default), `"global_cast_cooldown"` on a loadout, or `"global_cast_cooldown"` inside an encounter phase (phase > loadout > server config) to enforce a minimum tick pause between **any two casts** by the same caster across both AI and scripted entry points.
- **Independent timing fields:**
  - `cooldown` / `cooldown_multiplier` — wait time (ticks) before the *same* spell may be cast again (default: Iron's base cooldown × `balance.cooldownMultiplier`, min `balance.minCooldownTicks = 20`).
  - `global_cast_cooldown` — wait time (ticks) before *any* spell may be cast by that caster again (default: `balance.globalCastCooldownTicks = 0`).
  - `windup` — Magic NPCs' pre-cast aim/telegraph delay in ticks before Iron's starts casting (default: `targeting.castWindupTicks = 6`).
  - `cast_time` / `cast_time_multiplier` — Iron's native `LONG`/`CONTINUOUS` charge duration in ticks (default: Iron's effective cast time; ignored for `INSTANT` spells).
- **Per-spell error isolation.** If a third-party spell throws a runtime exception during casting, Magic NPCs isolates only that failing spell on a bounded exponential backoff (`40t → 80t → 160t → 320t → 600t` cap, reported as `[SPELL_ERROR_BACKOFF]` in `/magicnpcs why`) rather than locking the caster out of its other spells.
- **Mana regeneration** ticks on Iron's `MANA_REGEN_TICKS` cadence using Iron's `MAX_MANA` and `MANA_REGEN` attributes scaled by `balance.regenMultiplier`. Mana and live cooldown deadlines persist across chunk unloads and restarts via `magicnpcs_field`.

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
- **`support`** — Self-cast heals, defensive buffs, and ally-bound support spells. Range checks apply only when targeting an ally (`ALLY` recipient with `min_range`/`max_range`/`ally_radius`). Support spells fire both in combat and **out of combat** (when `balance.supportOutOfCombat = true`), provided the caster's health fraction is below `balance.supportHealthThreshold` (default `0.5`, i.e. 50% HP) or an attached reactive `condition` is satisfied. An out-of-combat `condition` without a self-health gate (`self_hp_below` or `when_recently_hurt`) still requires the caster to be hurt so idle NPCs do not loop self-buffs forever.
- **Reviewed support recipient policy (`RecipientPolicy`)** — Support entries map cleanly to `NATIVE_SELF` (`heal`, `greater_heal`, `oakskin`, `evasion`, `invisibility`, `spider_aspect`, `angel_wing`, `heartstop`), `ALLY_ENTITY` (`blessing_of_life`), `SELF_OR_EXPLICIT_ALLY` (`haste`), `ALLY_AREA_FIELD` (`healing_circle`), or `SELF_AREA_FIELD` (`cleanse`, `fortify`, `cloud_of_regeneration`). Placement and movement hazards (`shield`, `fang_ward`, `ice_block`, `frost_step`) are excluded from passive support and generated school pools; offensive spells placed under `role: "support"` are rejected (`[INVALID_SUPPORT_ROLE]`). Loadout entries may also specify `recipient` (`"enemy"`, `"self"`, `"ally"`, `"self_area"`), `recipient_health_at_most`, and `ally_radius`.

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
- **Protected bystanders** (`targeting.protectBystanders = true`) — Villagers (`AbstractVillager`, covering vanilla, MCA Reborn, More Villagers, and VillagersPlus), Iron Golems (`IronGolem`), and tamed animals (`TamableAnimal`). Hostile zombie villagers (both vanilla `ZombieVillager` and MCA `ZombieVillagerEntityMCA`) are never protected as allies and are accepted as valid guard enemies (MCA zombie villagers are also blocked from casting).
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

## Reactive per-spell conditions and encounter phases

Individual spell entries can include a `"condition"` object to restrict when that spell is eligible:

- `self_hp_below` — caster's HP fraction is strictly below this threshold (`0.0`–`1.0`).
- `self_hp_at_or_above` — caster's HP fraction is at or above this threshold (`0.0`–`1.0`); useful for cleanly ending phase-one attacks when phase two starts. (Must be strictly less than `self_hp_below` if both are present; never bypasses the out-of-combat support hurt gate.)
- `target_hp_below` — target's HP fraction is strictly below this threshold (`attack` spells only).
- `target_hp_at_or_above` — target's HP fraction is at or above this threshold (`attack` spells only; must be strictly less than `target_hp_below` if both are present).
- `enemies_within` + `enemies_radius` — at least `N` plausible enemies within `enemies_radius` blocks (default `8.0`).
- `when_recently_hurt` + `recent_damage_window` — caster took mob damage within the last `N` ticks (default `60`, clamped to vanilla's `100`-tick memory limit).

When `reactive.matchedConditionWeightBonus` is above `1.0`, spells whose condition currently passes receive that selection-weight multiplier. Set `reactive.enabled = false` to ignore all per-spell conditions globally.

### Declarative encounter `phases` (optional, 1.0.0+)

For multi-phase bosses or escalations, a loadout may optionally declare a `"phases"` array and tag individual spells with `"phase": "<id>"` (spells omitting `"phase"` remain eligible in every phase):

- **Deterministic precedence:** Phases are evaluated at decision time in descending `priority` order, breaking ties by stickiness (latched `once` phases, then active sticky phases) and declaration order.
- **Hysteresis & one-way latches:** `"hysteresis"` (`0.0`–`0.5`) widens active phase HP exit thresholds (`self_hp_below + hysteresis`, `self_hp_at_or_above - hysteresis`, `target_hp_below + hysteresis`, `target_hp_at_or_above - hysteresis`, clamped to `[0.0, 1.0]`) so healing slightly across a boundary does not oscillate; `"once": true` latches the phase for the rest of the fight (clearing only if the caster leaves combat and recovers to ≥99% HP, or dies).
- **Per-phase pacing:** A phase may set `"cooldown_multiplier"` and/or `"global_cast_cooldown"` without affecting other phases.
- **State preservation & `"once": true` latches:** Phase transitions never interrupt an active cast and never reset mana or active spell cooldowns. Phases marked `"once": true` stay latched across chunk unloads and server restarts (via `magicnpcs_field` Overworld saved data) once entered, and reset only when the caster is out of combat at `>= 99%` max health (or dies).

See [`datapack_samples/11_phased_boss/`](../datapack_samples/11_phased_boss/README.md) for a complete runnable two-phase boss pack.

### Migrating 0.6.x loadouts to 1.0.0

1. **Half-health offensive attacks (do not use `role: "support"`):** Earlier packs sometimes placed offensive spells under `"role": "support"` to trigger them below 50% HP. Since 0.9.2, `RecipientPolicy` strictly reserves `role: "support"` for verified self/ally heals and buffs and rejects offensive spells there (`/magicnpcs validate` and `/magicnpcs why` flag them as `[INVALID_SUPPORT_ROLE]`). Keep `"role": "attack"` and gate on caster HP instead:
   ```json
   {
     "spell": "irons_spellbooks:magic_missile",
     "level": 2,
     "role": "attack",
     "cooldown": 120,
     "condition": { "self_hp_below": 0.5 }
   }
   ```
   To cleanly *end* phase-one attacks at the same threshold, add `"self_hp_at_or_above": 0.5` or group them under declarative `"phases"`.
2. **High-regen multi-spell bosses casting too frequently in aggregate:** Large spell pools (8–10+ distinct spells) with abundant mana can legitimately rotate through *different* spells every `decisionIntervalTicks + windup` while honoring every spell's individual cooldown. Add `"global_cast_cooldown": 40` (2 seconds) on the loadout — or set `balance.globalCastCooldownTicks` globally — to pace total cast cadence without altering individual spell cooldowns.
3. **Timing units:** All `cooldown`, `global_cast_cooldown`, `windup`, and `cast_time` values are measured in real game ticks (`20` ticks = `1` second). `cooldown_multiplier` and `cast_time_multiplier` scale duration (`2.0` = twice as slow/long).
