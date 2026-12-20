# Magic NPCs documentation

## For players

Read these roughly in order the first time; each page stands on its own afterwards.

| Page | What it covers |
|---|---|
| [Getting started](GETTING_STARTED.md) | Requirements, controls, what casts out of the box, and your first 10 minutes |
| [Field lessons & village magic](FIELD_LESSONS_AND_VILLAGE_MAGIC.md) | Eight field lessons, Field Wraps, MCA Reborn resident profiles, trust, village buildings, and reciprocity |
| [Casting and combat](CASTING_AND_COMBAT.md) | Precedence, real Iron's cast channels, mana/difficulty scaling, telegraphs, friendly-fire safety, and caster movement |
| [School Tome and recipes](SCHOOL_TOME_AND_RECIPES.md) | Crafting grids for the School Tome, inspect/cycle controls, `#magicnpcs:spell_focuses`, and held-item gates |
| [Magic schools](schools.md) | Dynamic per-NPC school assignment for Recruits, Villagers, Easy NPC, and CustomNPCs |
| [Mob-friendly spells](mob-friendly-spells.md) | Which Iron's spells work well on mobs, `SUPPORTED` vs `UNSUPPORTED` verdicts, and AoE tips |
| [FAQ and troubleshooting](FAQ.md) | Answers to common setup, datapack, villager, add-on spell, and modded-AI issues |

## For server owners and pack makers

| Page | What it covers |
|---|---|
| [Commands](COMMANDS.md) | Complete `/magicnpcs` reference for inspection, validation, reconciliation, schools, and spell audits |
| [Configuration](CONFIGURATION.md) | Every option in `config/magicnpcs-common.toml` and `<world>/serverconfig/magicnpcs-server.toml`, plus `defaultconfigs/` |
| [Compatibility and NPC mods](COMPATIBILITY.md) | Villager Recruits, Easy NPC, CustomNPCs (`npc_traits` and scripts), generic adapters, and config-gated NPC mods |
| [Pack authors](PACK_AUTHORS.md) | Datapack paths, loadout resolution and JSON schema, spell manifests, tags, recipe overrides, and Forge events |
| [Loadout examples](loadouts/README.md) | Ready-to-copy templates for vanilla mobs and optional NPC mods, plus cooldown and cast-time tuning |
| [Iron's add-ons](compat/irons-addons.md) | Enabling add-on spells with spell manifests, capability overrides, namespace trust, and auditing |

## Reference

| Page | What it covers |
|---|---|
| [Iron's spell IDs](irons_spell_ids.md) | Static registry ID list by school (use `/magicnpcs spells` for the live list in your game) |
