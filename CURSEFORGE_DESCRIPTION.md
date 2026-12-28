# Magic NPCs

**Field lessons, village magic, phased boss casting, and real spells for your NPCs — on NeoForge 1.21.1 and Forge 1.20.1.**
Magic NPCs 1.0.0 brings full dual-loader parity (native **NeoForge 1.21.1 / Java 21** and **Forge 1.20.1 / Java 17**),
401 empirically verified spells across 12 popular Iron's add-ons, first-class phased offensive encounters,
bounded server performance & telemetry, optional **MCA: Kingdoms** settlement mage commissioning,
the **School Tome**, craftable **Field Wraps**, eight tactical **field lessons**, dedicated **MCA Reborn**
village magic and mentorship, and first-class support for **Villager Recruits**, **Easy NPC**, **CustomNPCs**,
and the **Runecraft** companion suite. Every dependency is optional — practical first-aid and fire-extinguishing
helpers work even without *Iron's Spells 'n Spellbooks* installed.

### New in 1.0.0 — NeoForge 1.21.1 parity, phased encounters, verified add-ons & performance

- **Native NeoForge 1.21.1 Parity:** Full feature, config, schema, localization, and integration parity alongside Forge 1.20.1 (Iron's `3.15.0–3.16.5`, MCA Reborn, Villager Recruits, Easy NPC, CustomNPCs-Unofficial, and MCA companion bridges).
- **401 Verified Add-on Spells Out of the Box:** Shipped empirically audited built-in manifests for 12 Iron's add-ons (`iss_elden_ring`, `aether_spellbooks`, `dnmmod`, `eclipse_arcana`, `gtbcs_geomancy_plus`, `somakespells`, `iss_magicfromtheeast`, `xzcnox_spell_extension`, `traveloptics`, `darkdoppelganger`, `wizardshelp`, `dacxirons` — 383 supported + 18 explicit refusals) while keeping unproven/player-only spells safely refused and honoring datapack overrides & filters.
- **Phased Boss Encounters:** Add `self_hp_at_or_above`, `target_hp_at_or_above`, and optional declarative `"phases"` (`priority`, `once`, `hysteresis`, per-phase cooldown multipliers and shared recovery floors) without resetting mana or cooldowns, plus a ready-to-drop `11_phased_boss` sample.
- **Casting Performance, Shared Recovery & Telemetry:** Hot-path `LineOfFire` caching, O(1) non-managed tick fast path, dirty-write elimination, per-spell runtime exception backoff, optional shared per-caster recovery floor (`balance.globalCastCooldownTicks` / `global_cast_cooldown`), and opt-in `/magicnpcs trace` diagnostics.
- **MCA: Kingdoms Settlement Mage Commissioning & Role Samples:** Optional `/magicnpcs commission <school>` (look-target within 5 blocks) and `/magicnpcs commission <targets> <school>` gated by live `SettlementAuthorityView` authority, plus the balanced `12_runecraft_roles` datapack sample.

### Core Systems — Field lessons and village magic

- **Overhauled School Tome UI:** Right-click an NPC to **Inspect**, sneak-right-click to jump to
  **Teach** with a safe before/after confirmation preview, or use in the air for **Field notes**
  (known lessons, lectern/enchanting-table study, and **Accept help** opt-in). Includes compact,
  high-contrast, and reduced-motion accessibility options and full keyboard navigation.
- **Eight Field Lessons & Field Wraps:** Teach helpers practical care (**First aid**, **Stop, drop
  and roll**) supplied with wool-and-string **Field Wraps**, or learn and pass on six Iron's
  tactical lessons (**Save a little mana**, **Brace for a blow**, **Lend a hand**, **Wait for an
  opening**, **Light the way**, **Cover the retreat**) via mentorship, watching casts, or study.
- **Dedicated MCA Reborn Support (`7.7.33+` / `7.8.5+1.21.1` on NeoForge · `7.7.1+` / `7.7.6+1.20.1` on Forge):** Six curated village profiles (Healer, Herbalist,
  Scholar, Smith, Warden, Sentry), adult/profession/chore/dialogue/peaceful awareness, trust &
  live family checks, Library/Armory/Infirmary village building bonuses, and optional safety &
  UX bridges for **MCA: Mob Compatibility**, **MCA: Crime**, **MCA: Kingdoms**, and
  **MCA: Conversations**.
- **Hardened Casting & Persistence:** Unified casting coordinator with verified ally/self recipient
  binding across all 18 Iron's support spells, stable per-actor spell sampling, durable Overworld
  mana/cooldown/knowledge storage (`magicnpcs_field`), and `/magicnpcs training` diagnostics.

No add-on mods, no tags, no code. One small JSON file is the entire opt-in.

## What it does

- **Datapack-driven.** Drop a JSON in `data/<pack>/spellcasters/` naming an entity type and a list of
  Iron's spells — that mob now casts them. **Your datapack always beats a loadout the mod itself
  ships**, so you never get a mix of your spells and ours. When two *datapacks* target one entity they
  **pool** by default; add `"replace": true` to override cleanly, or `"enabled": false` to switch a mob
  type off entirely. Vanilla mobs cast nothing until you opt them in. **Loadouts for mods that are not
  installed are skipped silently** — no error, just invisible until you install the mod; this
  distinguishes "the mod is absent" from "the datapack has a typo".

- **It tells you why.** `/magicnpcs why @e[type=minecraft:skeleton,sort=nearest,limit=1]` explains, for
  a live mob, exactly why it is or isn't casting right now — goal injection and heartbeat age,
  reconciliation state, the goal that's blocking it, state gates, target and line of sight, mana, and
  a per-spell table naming the first blocker for each spell. The table shows each goal's attack-goal
  detection (exact match, regex pattern, or unrecognised) so you can configure `native_attack: suppress`
  correctly for modded mobs. Diagnostic codes like `[BRAIN_AI]`, `[MANA_CLAMPED]` and `[GOAL_NOT_EVALUATED]`
  flag special conditions. `/magicnpcs validate` reports every loadout file it discovered and what
  happened to it — active, shadowed, suppressed, or **failed to load**. Type `/magicnpcs` for the full
  tree; every line it prints is a command you can paste.

- **Real Iron's casting.** Spells run Iron's own cast lifecycle — initiation, pre-cast, per-tick
  channelling, completion and cancellation — in the same order Iron's own casting mobs use. Channelled
  spells actually channel instead of firing once and stopping, and an interrupted cast is torn down
  cleanly rather than leaking. You get the genuine projectiles, particles and sounds. Mobs have a real
  mana pool that regenerates and gates how often they cast.

- **It refuses spells it hasn't verified.** Magic NPCs ships a reviewed, per-spell manifest of all 111
  core Iron's spells (checked against `3.16.4`) **plus** empirically audited built-in tables for 401 spells
  across 12 Iron's add-ons (383 supported + 18 explicit refusals). Anything unlisted — a spell from another
  add-on, or a newer Iron's than this build was checked against — is **skipped and reported**, not mis-fired,
  so a spell never silently spends mana and does nothing. A handful (`teleport`, `frost_step`, `blood_step`,
  `burning_dash`, `ray_of_siphoning`) are marked unsupported because Iron's prepares them through hooks a
  foreign mob cannot provide. Opt in to unlisted spells via a datapack manifest, `spells.trustedNamespaces`,
  `spells.capabilityOverrides`, or `spells.allowUnverifiedSpells`.

- **Coexists with a mob's own AI.** Mobs with built-in ranged attacks — the vanilla witch, modded
  casters — cast *alongside* that AI; a bow skeleton shoots **and** casts. Per-loadout
  `"native_attack"` lets you pick: `coexist` (default), `yield` (only when its own attack AI is idle),
  or `suppress` to convert it into a pure caster. Suppression is **reversible** — the original goals
  are held, not destroyed, and handed back intact when the loadout changes or the mod is disabled.

- **Casters that know where to stand.** A mob converted with `native_attack: suppress` has nothing left
  telling it where to position, so Magic NPCs keeps it in the band between the widest `min_range` and
  narrowest `max_range` of its own attack spells — backing off when a target closes inside that band,
  advancing when one drifts out, and holding still while channelling so it doesn't throw away its aim.
  Where the NPC's own mod has a command system this is respected: a Recruit holding a position gets a
  short leash, one following its owner a longer one, and one in a formation or marching doesn't move at
  all. Tunable with `balance.casterMovement` and `balance.casterMovementSpeed`.

- **You can see a cast coming.** Attack spells play a wind-up tell — particles tinted to the spell's
  Iron's school, plus a sound — so a fireball to the face isn't unannounced. All server-spawned vanilla
  effects, safe on dedicated servers. Configurable under `[feedback]`: `telegraphs`, `schoolParticles`,
  `telegraphGlow` (an outline during wind-up, off by default), `telegraphVolume`, and `minDangerTier`
  to telegraph only the spells actually worth dodging. Out-of-combat self-heals are never telegraphed.

- **Tune spell cast-time per NPC.** Each spell entry in a loadout can shorten or lengthen Iron's native
  cast using two optional fields: `cast_time` (absolute ticks) or `cast_time_multiplier` (scaling factor).
  `Gravity Fissure` at 15 ticks becomes 8 ticks with `"cast_time_multiplier": 0.5`, or exactly 6 with
  `"cast_time": 6`. The `windup` stays separate — a pre-cast wind-up your datapack adds. Omit both fields
  for exact backward compatibility.

- **Support out of combat.** A wounded support NPC heals itself without having to be attacked first, on
  its own slow cadence — and never at full health.

- **Magic schools, and a Tome to set them.** Assign an individual NPC one of the nine Iron's schools —
  fire, ice, lightning, holy, ender, blood, evocation, nature, eldritch. Its spell pool is built
  **dynamically** from that school, so it even picks up spells added by Iron's add-ons. Schools are
  assigned automatically on spawn (Recruits by chance and rank, villagers by profession, Easy NPCs by
  their own opt-in settings), and you can override any individual with the **`/magicnpcs school`**
  command or the craftable **School Tome**: right-click an NPC to open **Inspect**,
  sneak-right-click to open **Teach** with preview and confirmation (including **Stop casting** and
  **Use default**), or use in the air for **Field notes**. A manual choice
  outranks everything, and `/magicnpcs school auto` hands it back.

- **Smart and safe.** Casters check line of sight, range, mana and cooldowns; they won't cast while
  sleeping, dead, or on Peaceful, and mana scales with difficulty. Friendly-fire protection keeps
  villagers, iron golems, pets, owners and teammates out of the blast (players optionally too).

- **Deeply tunable.** A per-world server config covers the master switch, mana/cooldown/regen balance,
  decision cadence, difficulty and rank scaling, line-of-sight and friendly-fire rules, a spell
  allow/deny list (supporting `namespace:*` wildcards to include or exclude whole spell packs), equipment
  requirements, wind-up feedback, and the whole magic-school system. A second, pack-level config in
  `config/` holds the per-mod compat toggles, so modpack authors set them once instead of per world.
  Individual shipped loadouts can be switched off from config alone, with no datapack.

## Add-on spell support (spell manifests)

Magic NPCs 1.0.0 ships built-in audited compatibility for **401 spells across 12 popular Iron's add-ons**
out of the box. For any other add-on, Magic NPCs plays it safe: unlisted spells start `UNVERIFIED` until
declared. A datapack can declare what a spell does without editing the config file:

**Drop a spell manifest in `data/my_pack/spell_manifests/my_spells.json`:**

```json
{
  "format": 1,
  "verified_against": "Irons Spellbooks 1.21.1-3.16.4",
  "spells": {
    "mymod:fireball": "DIRECT",
    "mymod:heal_ally": "TARGET_ENTITY",
    "mymod:summon": "SUMMON"
  }
}
```

Pack it alongside your loadouts. The manifest is merged with others on reload, so multiple packs can
declare the same spells without conflict. `/magicnpcs spells` shows where each spell's support came from
(verified, datapack manifest, namespace trusted, or unverified); `/magicnpcs validate` explains how to
enable a spell that is blocked. `/magicnpcs audit spells` runs every registered spell past a real cast
session (op-only), proving which ones actually work as NPCs — useful for validating a new manifest or
diagnosing spell failures. An offline tool `tools/spell_manifest_audit.py` (Stdlib Python 3) helps
modpack authors draft manifests from a mod's spell classes.

Trusted single-target add-on spells (e.g., custom potions or buffs) can use the config keys
`spells.trustedNamespaces` (e.g., `["mymod"]` treats all `mymod:*` spells as safe) or a one-spell
override with `spells.capabilityOverrides` (e.g., `["mymod:custom_buff=DIRECT"]`). Both are weaker
claims than a manifest — no runtime verification, friendly-fire estimates only — but they work for
spells that follow the pattern.

## Purpose-built NPC mod support

Four NPC ecosystems get dedicated first-class integrations rather than generic loadouts:

**MCA Reborn** *(enabled by default on fresh installs via `compat.mca = true`)* — six curated village
profiles (Healer, Herbalist, Scholar, Smith, Warden, Sentry), adult/profession/chore/dialogue/peaceful
awareness, guard brain targeting (recognizing vanilla and MCA zombie villagers as enemies), trust and
family checks, Library/Armory/Infirmary building bonuses, and optional safety/authority/dialogue bridges
for **MCA: Mob Compatibility**, **MCA: Crime**, **MCA: Kingdoms** (including `/magicnpcs commission`),
and **MCA: Conversations**.

**Villager Recruits** *(progression-aware)* — recruits cast **only at enemies**, using Recruits' own
diplomacy rather than a reimplementation of it; they respect their command state (a recruit ordered
passive won't spell-spam, but may still heal itself); they scale mana and spell level with rank
(`balance.rankLevelPerRank`, `balance.rankLevelMaxBonus`); and a casting recruit that repositions still
honours a hold, follow or formation order rather than walking out of the line you put it in.

**Easy NPC** *(progression-aware, opt-in)* — an Easy NPC caster never casts an attack spell at its
**owner**, at a sibling NPC with the same owner, or at anything sharing its **faction**. It scales with
its Easy NPC **experience level**, won't cast while paused, and stays put when marked immovable or given
a home position. It also plugs into Easy NPC's own systems:

- **Cast from a dialog or trigger** — add an Easy NPC action of type `CUSTOM` reading
  `magicnpcs:cast <spell> [level] [self|target]`, e.g. `magicnpcs:cast irons_spellbooks:heal 2 self`.
- **Gate dialog options** on `magicnpcs:has_school`, `magicnpcs:can_cast` and `magicnpcs:has_mana`, so
  you never offer a player something the NPC can't actually do.
- **A `magicnpcs:cast_spell` objective**, registered with Easy NPC's own objective system.

Owner and faction protection stay active even with the integration switched off — disabling it stops
Easy NPCs casting, it never removes the rules about who they may not cast at.

**CustomNPCs-Unofficial** *(opt-in, version-pinned)* — respects authored factions, owners, retaliation
modes, dialog pauses, blocked jobs/roles, and movement modes, repairs injected goals after AI rebuilds,
supports `conditions.npc_traits`, and provides script triggers, a `cast_pre` veto handshake, a
`MagicNPCs` script global, and a stored-data mailbox.

Beyond those four, config-gated datapack support covers **Guard Villagers, MineColonies, Human Companions,
More Villagers and VillagersPlus** — each behind a toggle in `config/magicnpcs-common.toml` that defaults
**off**, so nothing changes until you opt in. Any owned or teamed NPC gets friendly-fire safety
automatically, with no hard dependency.

## Make any mob a spellcaster (datapacks)

A complete, minimal pack is two files under `<world>/datapacks/my_magic/`:

**`pack.mcmeta`** — for 1.21.1, `pack_format` is **48** (for 1.20.1, **15**):

```json
{ "pack": { "pack_format": 48, "description": "My Magic NPCs loadouts" } }
```

**`data/my_magic/spellcasters/skeleton.json`**:

```json
{
  "entity_type": "minecraft:skeleton",
  "max_mana": 100,
  "mana_regen": 10,
  "spells": [
    { "spell": "irons_spellbooks:magic_missile", "level": 1, "weight": 3, "max_range": 16.0, "role": "attack" },
    { "spell": "irons_spellbooks:heal", "level": 1, "role": "support" }
  ]
}
```

Run `/reload`. Every loaded mob is re-evaluated, so skeletons already standing there become casters
too — you don't need to respawn them.

To actually see a cast, give one something to fight: **Normal difficulty or harder**, a Survival or
Adventure player (a Creative player is not a valid hostile target), within the spell's `max_range` —
16 blocks in the example above — and in line of sight. An attack-only caster never casts while idle.
If nothing happens:

```mcfunction
/magicnpcs why @e[type=minecraft:skeleton,sort=nearest,limit=1]
```

It names the first thing standing in the way.

**There is a lot more in a loadout than the example shows.** Each spell entry also takes `min_range`,
`safety_radius` (friendly-fire clearance — widen it for AoE), `cast_chance`, `cooldown`,
`cooldown_multiplier`, `windup`, and a reactive `condition` block (`self_hp_below`, `target_hp_below`,
`enemies_within`, `when_recently_hurt`). At the root you can add `caster_chance` to make only some
skeletons mages, `profession` to scope a villager loadout to one job, `equipment` for weighted starting
gear, `pool_weight`, `goal_priority`, and a `conditions` block restricting the loadout by `dimensions`,
`biomes`, `difficulties`, `time`, `moon_phases`, `min_y`/`max_y`, `require_raid` or `require_storm`.
The full guide is in the README and `docs/loadouts/`.

## Commands

`/magicnpcs why` · `loadout entity` · `loadout id` · `validate` · `validate resource` · `validate id` ·
`spells` · `config` · `reconcile` · `audit spells` · `audit status` · `audit cancel` ·
`school info|set|reroll|clear|auto|pool` · `training inspect|validate|stats|unlock` ·
`trace on|off|status|recent|clear` · `commission` · `help`

## Requirements

- **Minecraft 1.21.1** on **NeoForge 21.1+** (tested against `21.1.268`, Java 21) **or Minecraft 1.20.1** on **Forge 47.4+** (tested against `47.4.16`, Java 17)
- **Iron's Spells 'n Spellbooks** — *optional* (required for spellcasting; practical field care & Tome work standalone) — plus its own dependencies
  **GeckoLib**, **Curios API**, **PlayerAnimator**, and **Iron's Lib** (for `3.16.2+`). Verified against `3.15.0`–`3.16.5` on both loaders.
- **MCA Reborn** (`7.7.33+`, tested `7.8.5+1.21.1` / `7.7.1+`, tested `7.7.6+1.20.1`) & optional MCA companions (`mcamobcompat`, `mcacrime`, `mcakingdoms`, `mcaconversations`) — *optional*
- **Villager Recruits** 1.15.0+ — *optional*, enables the recruit features
- **Easy NPC: Core** 7.11+ — *optional*, enables the Easy NPC features. The separate Easy NPC
  configuration-UI module is **not** required; a core-only install is fully supported.
- **CustomNPCs-Unofficial** (`1.21.1.20241226` / `1.20.1.20260711`) — *optional*, enables the CustomNPCs bridge.

Magic NPCs does not include any of these; install them separately. Every integration is optional and
loads safely whether or not that mod is present — with Iron's absent, spellcasting stays dormant while
the School Tome, Field Wraps, practical field care, and `/magicnpcs training` + `/magicnpcs trace`
remain fully functional.

## Notes

- Gameplay settings live per world in `<world>/serverconfig/magicnpcs-server.toml` (auto-synced to
  clients), installation-wide compat toggles live in `config/magicnpcs-common.toml`, and local Tome UI
  preferences live in `config/magicnpcs-client.toml`.
- Villagers given a school only cast offensively when something gives them a target — a guard or NPC
  mod, or the opt-in `schools.villagers.selfDefense`. (Raids don't: vanilla never targets for a
  villager.) Their normal peaceful behaviour is otherwise preserved.
- Mobs that don't use Minecraft's goal system at all (some animation- or brain-driven modded mobs)
  can't be reached by goal injection. `/magicnpcs why` shows this plainly rather than failing silently.
- Open source under **GNU GPL-3.0** — the same licence declared in the jar's `neoforge.mods.toml` /
  `mods.toml` and in the repository. If this project's CurseForge metadata says anything else, the
  GPL-3.0 declaration in the source is authoritative.
- Iron's Spells, MCA Reborn, Villager Recruits, Easy NPC, and CustomNPCs are optional dependencies —
  none is bundled or redistributed.
