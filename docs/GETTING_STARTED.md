# Getting started

Magic NPCs lets mobs and NPCs cast spells from **Iron's Spells 'n Spellbooks**, learn and pass on eight **field lessons**, and provide practical first aid with **Field Wraps**. Any entity type can become a spellcaster through a small datapack JSON file, while **MCA Reborn**, **Villager Recruits**, **Villagers**, **Easy NPC**, and **CustomNPCs** also support dedicated safety rules, progression scaling, and dynamic magic schools.

Magic NPCs soft-depends on Iron's Spells 'n Spellbooks and every supported NPC mod. It bundles no third-party classes or assets and loads cleanly if any optional mod is absent — without Iron's, the **School Tome**, **Field Wraps**, practical field care (*First aid* and *Stop, drop and roll*), and neutral `/magicnpcs training` / `/magicnpcs trace` commands remain fully active.

## Requirements

Install on both the **client** and the **server** for multiplayer (both sides register `magicnpcs:school_tome`, `magicnpcs:field_wrap`, crafting recipes, and the `magicnpcs:tome` protocol v1 channel).

### Platform builds

| Minecraft | Mod loader | Java | Loader floor (`mods.toml` / `neoforge.mods.toml`) | Tested loader version |
|---|---|---|---|---|
| **1.20.1** | **Minecraft Forge** | **Java 17** | `Forge 47+` (`47.4.0+` required by Iron's 3.15+) | `47.4.16` |
| **1.21.1** | **NeoForge** | **Java 21** | `NeoForge 21.1+` | `21.1.268` |

### Dependencies and optional integrations

| Mod | Requirement | 1.20.1 (Forge) | 1.21.1 (NeoForge) | Notes |
|---|---|---|---|---|
| **Magic NPCs** (`magicnpcs`) | Required | `1.0.0` | `1.0.0` | Both sides |
| **Iron's Spells 'n Spellbooks** (`irons_spellbooks`) | Optional (required for spellcasting) | `1.20.1-3.15.0` – `1.20.1-3.16.5` | `1.21.1-3.15.0` – `1.21.1-3.16.5` | Manifest verified against `3.16.4`; without Iron's, field care & Tome still work |
| **GeckoLib** | Iron's dependency | `4.8+` (tested `4.8.4`) | `4.7.5.1+` (tested `4.8.4`) | Required by Iron's Spells |
| **Curios API** | Iron's dependency | `5.4.7+` (tested `5.14.1+1.20.1`) | `9.0.5+1.21.0+` (tested `9.5.1+1.21.1`) | Required by Iron's Spells |
| **PlayerAnimator** | Iron's dependency | `1.0.2-rc1+` | `2.0.1+1.21.1+` (tested `2.0.4+1.21.1`) | Required by Iron's Spells |
| **Iron's Lib** (`irons_lib`) | Iron's `3.16.2+` dependency | `1.20.1-2.x` (tested `2.4.0`) | `1.21.1-2.x` (tested `2.4.0`) | Required when running Iron's `3.16.2+` |
| **MCA Reborn** (`mca`) | Optional | `7.7.1+` (tested `7.7.6+1.20.1`) | `7.7.33+` (tested `7.8.5+1.21.1`) | Dedicated integration enabled by default (`compat.mca = true`) |
| **Villager Recruits** (`recruits`) | Optional | `1.15.0+` (tested `1.15.2`) | `1.15.0+` (tested `1.15.2`) | Compiled Recruits adapter and four shipped recruit loadouts |
| **Easy NPC: Core** (`easy_npc`) | Optional | `7.11.0` – `<8.0` | `7.11.0` – `<8.0` (tested `7.11.0` & `7.24.0`) | Compiled Easy NPC adapter (`easy_npc_config_ui` is optional) |
| **CustomNPCs** (`customnpcs`) | Optional | `1.20.1.20260711` (GBPort Unofficial) | `1.21.1.20241226` (CustomNPCs-Unofficial) | Exact supported builds; enables bridge and script API |

Other NPC mods (**Guard Villagers**, **MineColonies**, **Human Companions**, **More Villagers**, **VillagersPlus**) are supported through config-gated datapack loadouts (default off in `config/magicnpcs-common.toml`) with no hard dependency. See [Compatibility](COMPATIBILITY.md).

## Controls

Magic NPCs adds **no custom keybinds**. Player interaction uses the **School Tome** (`magicnpcs:school_tome`):

- **Right-click an NPC** — open **Inspect** to view its role, source, assigned school, equipped field lesson, Field Wrap supplies, mana, cooldowns, and clearest status reason.
- **Sneak + Right-click an NPC** — jump straight to **Teach** with the next valid magic school highlighted for before/after preview and confirmation (or choose **Stop casting** / **Use default**).
- **Right-click in the air** — open **Field notes** to review known and available field lessons, study at a lectern or enchanting table, or toggle **Accept help**.

## What happens out of the box

- **Vanilla hostile mobs** (skeletons, witches, zombies, etc.) do **not** cast spells by default. You opt them in with a datapack loadout (see [Loadout examples](loadouts/README.md) and [Pack authors](PACK_AUTHORS.md)).
- **Field care and Field Wraps** work immediately — even without Iron's Spells installed. Every player starts knowing *First aid* and *Stop, drop and roll*, and can craft **Field Wraps** (`magicnpcs:field_wrap`) from wool and string to supply trained helpers. Six advancements (`magicnpcs:field/*`) track field progress.
- **MCA Reborn** (when installed, `compat.mca = true` on fresh installs) activates six curated resident profiles (Healer, Herbalist, Scholar, Smith, Warden, Sentry), villager mentorship, trust checks, and village building bonuses.
- **Villager Recruits** (when installed) have shipped loadouts for `recruit`, `bowman`, `crossbowman`, and `captain` (all with `allow_training: true`), and can also roll automatic magic schools (`schools.recruits.enabled = true`, `casterChance = 0.35`).
- **Villagers** (when `schools.villagers.enabled = true`) can automatically roll a school matching their profession (`cleric`, `librarian`, `weaponsmith`, `toolsmith`, `fletcher`, `farmer` by default, `casterChance = 0.5`). Unemployed villagers (`minecraft:none`) are skipped until they take a job. Vanilla villagers stay peaceful and only use support heals unless another mod gives them combat targeting or you enable `schools.villagers.selfDefense`.
- **Easy NPC** and **CustomNPCs** never roll random schools or accept datapack loadouts by default; both must be opted into in configuration.

## Your first 10 minutes

![Armed Recruits Captain, Recruit Bowman, and Cleric NPCs wielding Iron's Spells staves in a village](/screenshots/docs/magic-npcs/school-casters-village-squad.webp "Equip MCA villagers and Recruits mercenaries with Iron's Spells spell pools matched to their role.")

1. **Confirm your setup.** Launch your world with Forge 1.20.1 or NeoForge 1.21.1, Magic NPCs, and (for spellcasting) Iron's Spells 'n Spellbooks plus its dependencies. If you have operator permissions, run `/magicnpcs config` (with Iron's) or `/magicnpcs training stats` (standalone) to confirm detected mods and bridges.
2. **Craft a School Tome and Field Wraps.** Surround a **Book** with **2 Arcane Essence** (top/bottom) and **2 Blank Runes** (left/right) on a crafting table — or use the vanilla fallback recipe (Book + 2 Amethyst Shards + 2 Lapis Lazuli) when Iron's is absent. Craft **Field Wraps** from 1 wool + 1 string (yields 4). Both items also live in the **Tools & Utilities** creative tab. See [School Tome and recipes](SCHOOL_TOME_AND_RECIPES.md).
3. **Inspect or assign a school.** Find a Villager (such as a Cleric), MCA resident, or Villager Recruit and **right-click** it with the School Tome to open **Inspect**. **Sneak-right-click** (or switch to the **Schools** tab) to preview and confirm a magic school (`fire`, `ice`, `lightning`, `holy`, `ender`, `blood`, `evocation`, `nature`, or `eldritch`) or **Stop casting**.
4. **Watch a cast in combat.** Summon or lead an enemy near an offensive caster (like a Recruit). Before an attack spell fires, the caster displays a school-coloured particle and sound telegraph during its wind-up, snaps its aim toward the target, and runs Iron's full cast lifecycle (including channels on `LONG` spells).
5. **Make vanilla mobs cast (optional).** Copy [`skeleton.json`](loadouts/examples/skeleton.json) or [`witch.json`](loadouts/examples/witch.json) into `<world>/datapacks/my_magic/data/my_magic/spellcasters/` alongside a `pack.mcmeta` (`"pack_format": 15` on Minecraft 1.20.1, or `"pack_format": 48` on Minecraft 1.21.1), run `/reload`, and test against a Survival or Adventure target.
6. **Diagnose anything unexpected.** Run `/magicnpcs validate` to inspect every loaded file and `/magicnpcs why @e[type=minecraft:skeleton,sort=nearest,limit=1]` to see why a specific mob is or isn't casting right now.

## Where to go next

- Read [Field lessons & village magic](FIELD_LESSONS_AND_VILLAGE_MAGIC.md) to master practical field care, magical lessons, and MCA village bonuses.
- Read [Casting and combat mechanics](CASTING_AND_COMBAT.md) to understand mana, cooldowns, shared recovery, telegraphs, friendly-fire rules, caster repositioning, and multi-phase bosses.
- Read [Magic schools](schools.md) and [Mob-friendly spells](mob-friendly-spells.md) before designing encounters.
- Server owners and modpack authors should review [Commands](COMMANDS.md), [Configuration](CONFIGURATION.md), and [Pack authors](PACK_AUTHORS.md).
