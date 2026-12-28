# Pack author guide

Magic NPCs is datapack-driven. All shipped loadouts and tags live inside `mod:magicnpcs`, so any server datapack (`<world>/datapacks/<pack>/`) or pack loader (`config/openloader/data/<pack>/`) overrides or extends them cleanly.

- **Pack format:**
  - **Minecraft 1.20.1 (Forge):** `pack_format` is `15` (with `forge:data_pack_format: 15` if specified). Vanilla datapack folders are plural (`tags/items/`, `recipes/`, `advancements/`).
  - **Minecraft 1.21.1 (NeoForge):** `pack_format` is `48` for data packs (`34` for resource packs, `neoforge:data_pack_format: 48`). Vanilla datapack folders are singular (`tags/item/`, `recipe/`, `advancement/`, `function/`, `loot_table/`).
- **Reloading:** Run `/reload`. Reload listeners execute `SpellManifestLoader`, `LoadoutManager`, `TrainingReloadListener`, and (when Iron's is loaded) `SchoolPoolReporter`, and immediately queue every loaded mob (even mobs that were not casters yet) for reconciliation.

## Datapack paths and reload behavior

| Content | Path (1.20.1 Forge / 1.21.1 NeoForge) | Resolution / Merge | Takes effect |
|---|---|---|---|
| Spellcaster loadouts | `data/<namespace>/spellcasters/<name>.json` | Tier → `replace` → `pool_weight` | `/reload` |
| Spell manifests | `data/<namespace>/spell_manifests/<name>.json` | Merged in sorted resource-ID order (later wins with warning) | `/reload` |
| Field lessons | `data/<namespace>/field_lessons/<name>.json` | Strict JSON (max 256 files, 32 KiB/file); atomic paired publish with `resident_roles` | `/reload` |
| MCA resident roles | `data/<namespace>/resident_roles/<name>.json` | Strict JSON (max 128 files, 32 KiB/file); priority `[-100, 100]` per profession | `/reload` |
| Spell focuses item tag | `data/magicnpcs/tags/items/spell_focuses.json` (1.20.1) · `data/magicnpcs/tags/item/spell_focuses.json` (1.21.1) | Standard tag merge (`replace: false` appends) | `/reload` |
| School Tome & Field Wrap recipes | `data/magicnpcs/recipes/*.json` (1.20.1) · `data/magicnpcs/recipe/*.json` (1.21.1) | Standard recipe override | `/reload` |

> Magic NPCs' own folders are always plural on both loaders: **`spellcasters/`**, **`spell_manifests/`**, **`field_lessons/`**, and **`resident_roles/`**. Files placed elsewhere are never handed to Magic NPCs (`validate` / `training validate` cannot see them).

## Shipped datapack data

Magic NPCs ships the following resources inside its JAR (using singular vanilla folders `tags/item/`, `recipe/`, `advancement/` on 1.21.1 NeoForge):

- **Loadouts (`data/magicnpcs/spellcasters/`):** `recruit.json`, `bowman.json`, `crossbowman.json`, `captain.json` (all `allow_training: true`), `guard.json` (inert until `compat.guardvillagers = true`), and `customnpcs_example.json` (`"enabled": false` template)
- **Field lessons (`data/magicnpcs/field_lessons/`):** 8 shipped lessons (`dress_wounds`, `put_out_flames`, `second_wind`, `bark_guard`, `helping_hand`, `clear_shot`, `mark_threat`, `cold_retreat`) — see [Worked field lesson records](loadouts/examples/worked_lessons.md)
- **MCA resident roles (`data/magicnpcs/resident_roles/`):** 6 curated profiles (`healer`, `herbalist`, `scholar`, `smith`, `warden`, `sentry`)
- **Built-in add-on manifests (`data/magicnpcs/builtin_addon_manifests/`):** 12 empirically audited add-on tables covering 401 spells (evaluated at Tier 3, always outranked by Tier 1 config overrides and Tier 2 datapack manifests)
- **Item tags:** `data/magicnpcs/tags/items/spell_focuses.json` (optional `#irons_spellbooks:school_focus`) and `data/guidetome/tags/items/absorb_blocklist.json` (optional `magicnpcs:school_tome`)
- **Recipes & advancements:** `school_tome.json`, `school_tome_irons.json`, `field_wrap.json`, 6 field advancements (`magicnpcs:field/*`), and 3 recipe unlock advancements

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

- **Root keys:** `entity_type` (required unless bare shadow stub), `profession` (optional villager profession ID), `max_mana` (`100.0`), `mana_regen` (`10.0`), `spells` (required when `enabled` is `true`), `equipment`, `conditions`, `pool_weight` (`1`), `replace` (`false`), `enabled` (`true`), `goal_priority` (`0`–`99`), `native_attack` (`"coexist"`, `"suppress"`, `"yield"`), `caster_chance` (`0.0`–`1.0`), `allow_training` (`false`; permits non-operators with edit authority to replace, stop, or train an NPC using this loadout), `global_cast_cooldown` (optional per-caster recovery ticks between any two spells, overrides `balance.globalCastCooldownTicks`), `phases` (optional list of declarative encounter phases: `id`, `priority`, `condition`, `once`, `hysteresis`, `cooldown_multiplier`, `global_cast_cooldown`).
- **Spell entry keys:** `spell` (required), `level` (`1`), `weight` (`1`), `min_range` (`0.0`), `max_range` (`20.0`), `safety_radius` (`1.5`), `role` (`"attack"` or `"support"`), `recipient` (optional explicit recipient family: `"enemy"`, `"self"`, `"ally"`, `"self_area"`), `recipient_health_at_most` (optional `(0, 1]` ally HP threshold, ally support only), `ally_radius` (optional `[1, 12]` ally search radius intersected with `max_range`, ally support only), `phase` (optional phase ID declared in `phases`), `cast_chance`, `cooldown` (ticks, wins over `cooldown_multiplier`), `cooldown_multiplier`, `cast_time` (ticks, wins over `cast_time_multiplier`; applies to `LONG`/`CONTINUOUS` only), `cast_time_multiplier`, `windup` (ticks), `condition`, `require_held_item` (`false`), `required_items`, `required_hand` (`"main"`, `"off"`, `"either"`).
- **`conditions` keys (snapshot at reconcile time):** `dimensions`, `biomes` (IDs or `#tags`), `difficulties` (`peaceful`, `easy`, `normal`, `hard`), `time` (`day`, `night`, `any`; skipped in fixed-time dimensions), `min_y`, `max_y`, `require_raid`, `require_storm`, `moon_phases` (`0`–`7`), `npc_traits` (`all_of`, `any_of`, `none_of`).
- **`condition` keys (evaluated live per decision):** `self_hp_below`, `self_hp_at_or_above`, `target_hp_below`, `target_hp_at_or_above`, `enemies_within`, `enemies_radius` (`8.0`), `when_recently_hurt`, `recent_damage_window` (`60`, clamped to `100`).

## Field lessons (`data/<namespace>/field_lessons/*.json`) and resident roles (`data/<namespace>/resident_roles/*.json`)

Both catalogs are loaded atomically by `TrainingReloadListener` (strict UTF-8, duplicate-key rejection, unknown-key rejection, 32 KiB per-file limit, max 256 lessons and 128 roles). On reload errors, the prior coherent pair is retained while corrupt override IDs are suppressed. Verify changes with `/magicnpcs training validate`.

- **Field lessons:** `format` (`1`), `enabled` (`true`; complete tombstone `{"format": 1, "enabled": false}`), `action` (`dress_wounds`, `put_out_flames`, `second_wind`, `bark_guard`, `helping_hand`, `clear_shot`, `mark_threat`, `cold_retreat`), `spell` (required for magical lessons, forbidden for practical), `title`, `description`, `icon` (`.png` resource location), `min_range`, `range` (`[1, 24]`), `threshold` (`(0, 1]`), `cooldown` (`[20, 72000]`), `amount` (`[1, 6]`), `windup` (`[0, 100]`), `safety_radius` (`[0, 8]`), `starting` (`true` allowed only on practical lessons). See [Worked field lesson records](loadouts/examples/worked_lessons.md).
- **Resident roles (MCA Reborn):** `format` (`1`), `enabled` (`true`; tombstone `{"format": 1, "enabled": false}`), `professions` (1–16 unique profession IDs), `role` (`"civilian"` or `"defender"` — civilians cannot declare `attack` spells), `priority` (`[-100, 100]`), `chance` (`[0, 1]`), `max_mana` (`[1, 1000]`), `mana_regen` (`[0, 20]`), `subjects` (up to 16 lesson IDs), `spells` (up to 8 spell entries; adds resident-only `trigger` (`"ordinary"`, `"injured_recently"`, `"wounded_self"`) and `self_threshold` `(0, 1]` for `self` support). See [`docs/loadouts/examples/custom_resident_role.json`](loadouts/examples/custom_resident_role.json).

See [Loadout examples](loadouts/README.md) and the repository's `datapack_samples/` directory for twelve runnable sample packs (including `datapack_samples/11_phased_boss/` and `datapack_samples/12_runecraft_roles/`) covering every field.

### Quick copy-paste recipes by NPC type

- **Vanilla NPC (profession-scoped cleric):**
  ```json
  { "entity_type": "minecraft:villager", "profession": "minecraft:cleric", "max_mana": 90, "mana_regen": 8,
    "spells": [{ "spell": "irons_spellbooks:heal", "level": 2, "role": "support", "cooldown": 160 }] }
  ```
- **Mob with native ranged/Brain AI (coexist + shared recovery floor):**
  ```json
  { "entity_type": "minecraft:witch", "native_attack": "coexist", "global_cast_cooldown": 30,
    "max_mana": 140, "mana_regen": 10,
    "spells": [{ "spell": "irons_spellbooks:acid_orb", "level": 2, "role": "attack", "cooldown": 100 }] }
  ```
- **Villager Recruit override (with `allow_training: true`):**
  ```json
  { "entity_type": "recruits:recruit", "allow_training": true, "max_mana": 120, "mana_regen": 10,
    "spells": [{ "spell": "irons_spellbooks:magic_missile", "level": 2, "role": "attack", "cooldown": 80 },
               { "spell": "irons_spellbooks:heal", "level": 1, "role": "support", "cooldown": 200 }] }
  ```
- **Easy NPC / CustomNPCs (remember `compat.<mod> = true` in `magicnpcs-common.toml`):**
  ```json
  { "entity_type": "customnpcs:customnpc",
    "conditions": { "npc_traits": { "all_of": ["customnpcs:job/guard", "customnpcs:retaliate/fight"] } },
    "max_mana": 150, "mana_regen": 12,
    "spells": [{ "spell": "irons_spellbooks:firebolt", "level": 2, "role": "attack", "cooldown": 80 }] }
  ```
- **MCA Reborn resident (role-scoped guard, safe with `allowUnscopedLoadouts = false`):**
  ```json
  { "entity_type": "mca:male_villager",
    "conditions": { "npc_traits": { "all_of": ["magicnpcs:resident/adult", "magicnpcs:role/guard"] } },
    "global_cast_cooldown": 40, "max_mana": 110, "mana_regen": 6,
    "spells": [{ "spell": "irons_spellbooks:guiding_bolt", "level": 2, "role": "attack", "cooldown": 120 }] }
  ```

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

Create `data/magicnpcs/tags/items/spell_focuses.json` (1.20.1 Forge) or `data/magicnpcs/tags/item/spell_focuses.json` (1.21.1 NeoForge) in your datapack (`"replace": false` merges with Iron's `#irons_spellbooks:school_focus`):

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

Create `data/magicnpcs/recipes/school_tome_irons.json` or `school_tome.json` on 1.20.1 Forge (or `data/magicnpcs/recipe/school_tome_irons.json` / `school_tome.json` on 1.21.1 NeoForge, using `neoforge:conditions` and `"result": { "id": "magicnpcs:school_tome", "count": 1 }`):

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

## Java API events (`MinecraftForge.EVENT_BUS` / `NeoForge.EVENT_BUS`)

Modders integrating with Magic NPCs can listen to two events using only vanilla and Magic NPCs types (no Iron's or NPC-mod imports needed). On Forge 1.20.1 they are posted on `MinecraftForge.EVENT_BUS` (`Pre` is annotated `@Cancelable`); on NeoForge 1.21.1 they are posted on `NeoForge.EVENT_BUS` (`Pre` implements `ICancellableEvent`):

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
