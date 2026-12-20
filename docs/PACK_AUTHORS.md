# Pack author guide

Magic NPCs is datapack-driven. All shipped loadouts and tags live inside `mod:magicnpcs`, so any server datapack (`<world>/datapacks/<pack>/`) or pack loader (`config/openloader/data/<pack>/`) overrides or extends them cleanly.

- **Pack format (1.20.1):** `pack_format` is `15` (with `forge:data_pack_format: 12` if specified).
- **Reloading:** Run `/reload`. Reload listeners execute `SpellManifestLoader` first, then `LoadoutManager`, then `SchoolPoolReporter`, and immediately queue every loaded mob (even mobs that were not casters yet) for reconciliation.

## Datapack paths and reload behavior

| Content | Path | Resolution / Merge | Takes effect |
|---|---|---|---|
| Spellcaster loadouts | `data/<namespace>/spellcasters/<name>.json` | Tier → `replace` → `pool_weight` | `/reload` |
| Spell manifests | `data/<namespace>/spell_manifests/<name>.json` | Merged in sorted resource-ID order (later wins with warning) | `/reload` |
| Spell focuses item tag | `data/magicnpcs/tags/items/spell_focuses.json` | Standard tag merge (`replace: false` appends) | `/reload` |
| School Tome recipes | `data/magicnpcs/recipes/school_tome.json`, `school_tome_irons.json` | Standard recipe override | `/reload` |

> Folder names are plural: **`spellcasters/`** and **`spell_manifests/`**. Files placed elsewhere are never handed to Magic NPCs (`validate` cannot see them).

## Shipped datapack data

Magic NPCs ships the following generated resources inside its JAR:

- `data/magicnpcs/spellcasters/recruit.json` (`recruits:recruit`)
- `data/magicnpcs/spellcasters/bowman.json` (`recruits:bowman`)
- `data/magicnpcs/spellcasters/crossbowman.json` (`recruits:crossbowman`)
- `data/magicnpcs/spellcasters/captain.json` (`recruits:captain`)
- `data/magicnpcs/spellcasters/guard.json` (`guardvillagers:guard`, inert until `compat.guardvillagers = true`)
- `data/magicnpcs/spellcasters/customnpcs_example.json` (`customnpcs:customnpc`, `"enabled": false` template)
- `data/magicnpcs/tags/items/spell_focuses.json` (optional `#irons_spellbooks:school_focus`)
- `data/magicnpcs/recipes/school_tome.json` and `data/magicnpcs/recipes/school_tome_irons.json`

## Loadout precedence and pooling

Multiple files targeting the same effective key (`entity_type` + optional `profession`) resolve at load time in three stages:

1. **Source tier:** A **datapack** loadout always beats a **mod-jar** loadout for the same key (no `"replace": true` needed to replace shipped loadouts).
2. **`replace`:** Among the remaining tier winners, if any sets `"replace": true`, all non-replace loadouts for that key are discarded (`SHADOWED`).
3. **Pool:** Remaining active loadouts pool by `pool_weight`. Each mob sticky-picks one variant on first assignment and persists the choice across reloads.

### Turning a mob off or writing a shadow stub

- **Group suppression:** `{ "entity_type": "minecraft:skeleton", "enabled": false, "replace": true }` (an `enabled: false` loadout may omit `"spells"`).
- **Same-path bare shadow stub:** Placing `{ "enabled": false }` at the exact same resource path as an underlying loadout infers `entity_type` (and `profession`) from the shadowed file.

## Complete spellcaster loadout example

`_comment`, `__comment`, and `$comment` keys are allowed at any object level without failing `general.strictLoadoutSchema`.

```json
{
  "_comment": "Example battlemage skeleton with equipment, world conditions, reactive spells, and cast_time override",
  "entity_type": "minecraft:skeleton",
  "replace": true,
  "enabled": true,
  "caster_chance": 0.35,
  "pool_weight": 2,
  "native_attack": "suppress",
  "goal_priority": 2,
  "max_mana": 160,
  "mana_regen": 12,
  "equipment": {
    "mainhand": [
      { "item": "irons_spellbooks:pyrium_staff", "weight": 5 },
      { "item": "irons_spellbooks:graybeard_staff", "weight": 1 }
    ],
    "offhand": [ "minecraft:shield" ],
    "chance": 0.5,
    "only_if_empty": true
  },
  "conditions": {
    "dimensions": [ "minecraft:overworld" ],
    "biomes": [ "#minecraft:is_forest", "minecraft:plains" ],
    "difficulties": [ "normal", "hard" ],
    "time": "night",
    "min_y": 0,
    "max_y": 128,
    "require_raid": false,
    "require_storm": false,
    "moon_phases": [ 0, 1, 7 ]
  },
  "spells": [
    {
      "spell": "irons_spellbooks:gravity_fissure",
      "level": 1,
      "weight": 2,
      "role": "attack",
      "min_range": 6.0,
      "max_range": 24.0,
      "safety_radius": 4.0,
      "cast_chance": 0.85,
      "cooldown": 160,
      "windup": 0,
      "cast_time": 6,
      "require_held_item": true,
      "required_items": [ "#magicnpcs:spell_focuses" ],
      "required_hand": "main",
      "condition": {
        "enemies_within": 2,
        "enemies_radius": 8.0
      }
    },
    {
      "spell": "irons_spellbooks:magic_missile",
      "level": 1,
      "weight": 3,
      "role": "attack",
      "min_range": 0.0,
      "max_range": 18.0,
      "safety_radius": 1.5,
      "cooldown_multiplier": 1.0,
      "windup": 8,
      "condition": {
        "target_hp_below": 0.4
      }
    },
    {
      "spell": "irons_spellbooks:heal",
      "level": 1,
      "weight": 1,
      "role": "support",
      "cooldown": 200,
      "condition": {
        "self_hp_below": 0.45,
        "when_recently_hurt": true,
        "recent_damage_window": 60
      }
    }
  ]
}
```

### Schema field summary

- **Root keys:** `entity_type` (required unless bare shadow stub), `profession` (optional villager profession ID), `max_mana` (`100.0`), `mana_regen` (`10.0`), `spells` (required when `enabled` is `true`), `equipment`, `conditions`, `pool_weight` (`1`), `replace` (`false`), `enabled` (`true`), `goal_priority` (`0`–`99`), `native_attack` (`"coexist"`, `"suppress"`, `"yield"`), `caster_chance` (`0.0`–`1.0`).
- **Spell entry keys:** `spell` (required), `level` (`1`), `weight` (`1`), `min_range` (`0.0`), `max_range` (`20.0`), `safety_radius` (`1.5`), `role` (`"attack"` or `"support"`), `cast_chance`, `cooldown` (ticks, wins over `cooldown_multiplier`), `cooldown_multiplier`, `cast_time` (ticks, wins over `cast_time_multiplier`; applies to `LONG`/`CONTINUOUS` only), `cast_time_multiplier`, `windup` (ticks), `condition`, `require_held_item` (`false`), `required_items`, `required_hand` (`"main"`, `"off"`, `"either"`).
- **`conditions` keys (snapshot at reconcile time):** `dimensions`, `biomes` (IDs or `#tags`), `difficulties` (`peaceful`, `easy`, `normal`, `hard`), `time` (`day`, `night`, `any`; skipped in fixed-time dimensions), `min_y`, `max_y`, `require_raid`, `require_storm`, `moon_phases` (`0`–`7`), `npc_traits` (`all_of`, `any_of`, `none_of`).
- **`condition` keys (evaluated live per decision):** `self_hp_below`, `target_hp_below`, `enemies_within`, `enemies_radius` (`8.0`), `when_recently_hurt`, `recent_damage_window` (`60`, clamped to `100`).

See [Loadout examples](loadouts/README.md) and the repository's `datapack_samples/` directory for ten runnable sample packs covering every field.

## Spell manifests (`data/<namespace>/spell_manifests/*.json`)

Use a spell manifest to declare mob-cast capabilities for Iron's add-on spells:

```json
{
  "format": 1,
  "verified_against": "traveloptics 1.20.1, tested in-game",
  "spells": {
    "traveloptics:tidal_lance": "TARGET_ENTITY",
    "traveloptics:aqua_affinity": "DIRECT",
    "traveloptics:tidal_wave": "TARGET_AREA"
  }
}
```

- **Supported capabilities:** `DIRECT`, `TARGET_ENTITY`, `TARGET_AREA`, `GROUND_AOE_FORWARD`, `SUMMON`, `ADDON_DEFAULT`.
- **Unsupported / refused capabilities:** `MULTI_TARGET`, `SPECIAL_PREPARATION`, `PLAYER_ONLY`, `UTILITY_NON_COMBAT`, `UNVERIFIED`.
- Any root key starting with `_` (such as `"_review"`) is ignored by the parser.
- Run the offline Python 3 heuristic script from the repo (`python3 tools/spell_manifest_audit.py <mods_dir> --out <out_dir>`) to generate draft manifests, then verify with `/magicnpcs audit spells <namespace>`. See [Iron's add-ons guide](compat/irons-addons.md) for the full workflow.

## Extending `#magicnpcs:spell_focuses`

Create `data/magicnpcs/tags/items/spell_focuses.json` in your datapack (`"replace": false` merges with Iron's `#irons_spellbooks:school_focus`):

```json
{
  "replace": false,
  "values": [
    "minecraft:blaze_rod",
    "irons_spellbooks:pyrium_staff"
  ]
}
```

## Overriding the School Tome recipe

Create `data/magicnpcs/recipes/school_tome_irons.json` (when Iron's is installed) or `data/magicnpcs/recipes/school_tome.json` (fallback) using standard Forge `forge:conditional` or `minecraft:crafting_shaped` JSON:

```json
{
  "type": "minecraft:crafting_shaped",
  "pattern": [
    " g ",
    "gbg",
    " g "
  ],
  "key": {
    "b": { "item": "minecraft:book" },
    "g": { "item": "minecraft:gold_ingot" }
  },
  "result": {
    "item": "magicnpcs:school_tome"
  }
}
```

## Java API events (`MinecraftForge.EVENT_BUS`)

Modders integrating with Magic NPCs can listen to two events using only vanilla and Magic NPCs types (no Iron's or NPC-mod imports needed):

- **`com.otectus.magicnpcs.api.event.MagicNpcCastEvent`**
  - `Pre` (`@Cancelable`, call `setCancelReason(String)` before cancelling; fired before mana/cooldown are spent)
  - `Started` (mana spent, cooldown started)
  - `Completed`
  - `Cancelled` (with `getReason()`)
  - Accessors: `getCaster()`, `getSpellId()`, `getSpellLevel()`, `getTarget()` (nullable), `getSource()` (`AI` or `SCRIPT`).
- **`com.otectus.magicnpcs.api.event.MagicNpcSchoolChangedEvent`**
  - Accessors: `getEntity()`, `getOldSchool()`, `getNewSchool()`, `getMode()` (`AUTO`, `MANUAL_SCHOOL`, `MANUAL_DISABLED`), `getSource()` (`TOME`, `COMMAND`, `AUTO_ROLL`, `CLEAR`, `RETURN_TO_AUTO`, `SCRIPT`).

## World upgrades and pack changes

- **Adding Magic NPCs or new datapack loadouts to an existing save:** Safe. Mobs reconcile on chunk load, `/reload`, or `/magicnpcs reconcile`.
- **Upgrading from 0.5.x or earlier:** Move any `[compat]` toggles and `general.debugLogging` from `<world>/serverconfig/magicnpcs-server.toml` into `config/magicnpcs-common.toml`.
- **Removing a datapack loadout:** Remove the JSON and run `/reload` (or `/magicnpcs reconcile`). Mobs revert to any remaining loadout, automatic school, or non-caster state cleanly.
