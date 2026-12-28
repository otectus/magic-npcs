# 11 — Two-Phase Boss

An independently installable **two-phase boss encounter** showing how to build health-triggered
offensive phases in Magic NPCs 0.9.4+ without misusing `role: "support"`.

## Files

| File | `entity_type` | Phases | Notes |
|---|---|---|---|
| `wither_skeleton_boss.json` | `minecraft:wither_skeleton` | `phase_one` (≥ 50% HP), `enraged` (< 50% HP) | Clean phase-1 exit, latched phase-2 escalation, shared recovery pacing, and unphased safe self-healing |

## What this teaches

- **Declarative `phases`:**
  - `phase_one` uses `"self_hp_at_or_above": 0.5` at priority `1` and sets a slower
    `global_cast_cooldown: 35`.
  - `enraged` uses `"self_hp_below": 0.5` at priority `10`, latches for the rest of the fight
    (`"once": true`) with `"hysteresis": 0.1`, tightens `cooldown_multiplier: 0.8`, and tightens
    `global_cast_cooldown: 20`.
- **Safe attack vs support separation:**
  - Phase-two attacks (`wither_skull`, `firebolt`) use `"role": "attack"` and `"phase": "enraged"`,
    so they require an eligible hostile target and respect friendly-fire and line-of-sight checks.
  - `irons_spellbooks:heal` omits `"phase"` and uses `"role": "support"` with
    `"self_hp_below": 0.45`, remaining safe and available across both phases.
- **No free resets:** Transitioning from `phase_one` into `enraged` never resets the boss's mana or
  active cooldowns and never interrupts a cast already in progress.

## Prerequisites

Iron's Spells 'n Spellbooks. No `[compat]` toggle needed (`minecraft:wither_skeleton` is vanilla).

## Try it

```
/summon minecraft:wither_skeleton ~ ~ ~
/magicnpcs loadout entity @e[type=minecraft:wither_skeleton,limit=1,sort=nearest]
/magicnpcs why @e[type=minecraft:wither_skeleton,limit=1,sort=nearest]
```

Damage the boss below 50% HP in combat and run `/magicnpcs why` again: `encounter phase` switches
from `phase_one` to `enraged (priority 10, once, cdx=0.8, gcd=20t)`, `phase_one` spells show
`[PHASE_INACTIVE]`, and `enraged` spells unlock without resetting mana or existing cooldowns.

> **Alternative without `phases`:** For a single boss spell unlocked below 50% HP, you do not even
> need a `phases` block — put `"role": "attack"` and `"condition": { "self_hp_below": 0.5 }`
> directly on the spell entry (and optionally `"self_hp_at_or_above": 0.5` on phase-one spells).
