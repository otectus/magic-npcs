# Commands

All commands live under `/magicnpcs`. The neutral command root (`/magicnpcs`, `/magicnpcs help`, and `/magicnpcs training ...`) registers unconditionally even when **Iron's Spells 'n Spellbooks** is absent; Iron's casting diagnostics (`why`, `loadout`, `validate`, `spells`, `config`, `reconcile`, `school`, `audit`) register when Iron's is present.

- Every intermediate branch (`loadout`, `school`, `audit`, `why`, `validate resource`, etc.) prints its complete, executable forms and a copy-paste selector example rather than failing with a syntax error.
- Everything except `/magicnpcs reconcile`, `/magicnpcs school set`, `/magicnpcs school reroll`, `/magicnpcs school clear`, `/magicnpcs school auto`, and `/magicnpcs audit spells` is strictly read-only — running diagnostics writes no entity data and consumes no RNG.
- `<angle brackets>` denote placeholders; do not type the brackets.

## Index and inspection

| Command | Permission | What it does |
|---|---|---|
| `/magicnpcs` | `0` | Prints the command index, Iron's/Recruits presence, active/rejected loadout counts, and catalog generation. |
| `/magicnpcs help` | `0` | Alias of `/magicnpcs` for discoverability. |
| `/magicnpcs why <targets>` | `2` | Explains why up to 5 live mobs are or are not casting right now (goal injection, catalog staleness, adapters, movement policy, goal table with `native-attack` match mode, `[BRAIN_AI]`, flag contention, state gates, heartbeat age, target/LOS, mana + `[MANA_CLAMPED]`, and per-spell blockers). |
| `/magicnpcs config` | `2` | Shows the real config paths, catalog/reconcile status, dependency & CustomNPCs bridge status, manifest vs. registry summary, spell trust/overrides/manifests, casting policy, safety rules, `[builtinLoadouts]`, `[compat]` toggles, and `[schools]` summary. |
| `/magicnpcs spells [filter]` | `2` | Lists registered Iron's spell IDs (case-insensitive substring filter, up to 60 rows) with provenance (`V` verified, `O` config override, `M` datapack manifest, `T` namespace-trusted, `U` unverified), school, rarity, default cooldown, cast type, and unverified fix hint. |

## Loadouts and validation

| Command | Permission | What it does |
|---|---|---|
| `/magicnpcs loadout entity <targets>` | `2` | Compares the **desired** loadout a live mob resolves to against the **installed** loadout its goal is running (`STALE` if they differ), and lists each spell with any live skip reason. |
| `/magicnpcs loadout id <entity_type>` | `2` | Shows every active loadout for an entity type, warns if its `[compat]` toggle is off or `disabledEntityTypes` blocks it, and lists any inactive records for that type. |
| `/magicnpcs validate` | `2` | Reports every discovered loadout file across all statuses (`ACTIVE`, `SHADOWED`, `SUPPRESSED`, `REJECTED`, `SKIPPED (mod absent)`), runs Iron's spell checks, and summarizes spell provenance and whitelist/blacklist exclusions. |
| `/magicnpcs validate resource <resource_id>` | `2` | Inspects one discovered loadout resource by ID (for example `my_magic:skeleton` for `data/my_magic/spellcasters/skeleton.json`). |
| `/magicnpcs validate id <entity_type>` | `2` | Inspects every discovered loadout file targeting one entity type, regardless of status. |
| `/magicnpcs reconcile` | `2` | Queues every loaded mob across all dimensions for reconciliation (same path as `/reload`, processed in batches of `general.reconcileBatchSize`). |
| `/magicnpcs reconcile <targets>` | `2` | Immediately reconciles the selected mobs against current datapacks and config. |

## Magic schools

Requires `schools.control.commandPermissionLevel` (default `2`). When `schools.control.commandEnabled = false`, only `/magicnpcs school pool` remains active so server operators can still diagnose empty pools.

| Command | What it does |
|---|---|
| `/magicnpcs school info <targets>` | Shows each NPC's stored school, assignment mode (`AUTO`, `MANUAL_SCHOOL`, `MANUAL_DISABLED`), and which source actually drives it. |
| `/magicnpcs school set <targets> <school>` | Manually assigns a school (for example `irons_spellbooks:fire`), overriding any datapack loadout. Reports per-NPC failure reasons if unassigned. |
| `/magicnpcs school reroll <targets>` | Shuffles allowed schools (excluding the current one) and picks the first yielding a castable spell pool; if none succeeds, lists every school tried and why each failed. |
| `/magicnpcs school clear <targets>` | Marks each target as a sticky non-caster (`MANUAL_DISABLED`) and removes its casting goal so it stays off across reloads. |
| `/magicnpcs school auto <targets>` | Clears any manual override (`AUTO`), returning the NPC to datapack loadout or automatic spawn-roll assignment. |
| `/magicnpcs school pool [school]` | Lists survivor spells and per-filter drop reasons for one school (or survivor counts for all allowed schools when omitted). |

## Empirical spell auditing

Used to test add-on spells and draft or verify datapack spell manifests (permission level `2`, one run at a time per server). Reports are written to `<gamedir>/magicnpcs/audit-spells-<timestamp>.txt` and `.json`.

| Command | What it does |
|---|---|
| `/magicnpcs audit spells` | **RESOLVE mode:** spawns two temporary no-AI invulnerable zombie dummies and probes every registered spell's resolution, provenance, enabled status, cast type, mana, cast time, and pre-cast checks with no world effects. |
| `/magicnpcs audit spells <namespace>` | Runs RESOLVE mode filtered to a single spell namespace (for example `traveloptics`). |
| `/magicnpcs audit spells cast` | **CAST mode (disposable worlds only):** runs every registered spell through a real `MobCastSession` (2-tick cast duration) on the dummies, recording mana deltas (`manaD`), nearby entity deltas (`entD`), and `NO_OBSERVABLE_EFFECT` warnings. Spawns real projectiles, summons, and block changes. |
| `/magicnpcs audit spells <namespace> cast` | Runs CAST mode filtered to one spell namespace (disposable worlds only). |
| `/magicnpcs audit status` | Shows progress (`n/total`) and mode of the currently running audit. |
| `/magicnpcs audit cancel` | Stops the running audit, removes its dummy entities, and writes the partial report collected so far. |

## Field training & runtime diagnostics (Iron's-free)

Requires `schools.control.commandPermissionLevel` (default `2`). Available both standalone and with Iron's Spellbooks.

| Command | What it does |
|---|---|
| `/magicnpcs training inspect <targets>` | Shows actor classification, identity domain, eligibility, school mode, equipped lesson, demonstration status, wrap uses, edit lock remaining, actor revision, and durable economy snapshot. |
| `/magicnpcs training validate` | Reports loaded `field_lessons` and `resident_roles` counts, catalog epoch, and any validation problems with pack/pointer details. |
| `/magicnpcs training stats` | Shows server-indexed mob count, queue depth & max age, discovery counts, active leases/claims, aid scan saturations, open Tomes, active courses/watches/field care, `magicnpcs_field` datastore stats, and every optional bridge status. |
| `/magicnpcs training unlock <target>` | Clears a public helper's active 1,200-tick cross-player edit lock without altering assignments or lessons. |

## Copy-paste diagnostic examples

```mcfunction
/magicnpcs validate
/magicnpcs config
/magicnpcs loadout id minecraft:skeleton
/magicnpcs loadout entity @e[type=minecraft:skeleton,sort=nearest,limit=1]
/magicnpcs why @e[type=minecraft:skeleton,sort=nearest,limit=1]
/magicnpcs school pool irons_spellbooks:fire
```
