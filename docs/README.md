# Magic NPCs documentation

Documentation for **Magic NPCs 1.0.0** on **Minecraft 1.21.1 (NeoForge, Java 21)** (with full feature parity alongside Minecraft 1.20.1 Forge).

## For players

Read these roughly in order the first time; each page stands on its own afterwards.

| Page | What it covers |
|---|---|
| [Getting started](GETTING_STARTED.md) | Requirements for NeoForge 1.21.1, controls, standalone vs. Iron's setup, and your first 10 minutes |
| [Field lessons & village magic](FIELD_LESSONS_AND_VILLAGE_MAGIC.md) | Eight field lessons, Field Wraps, six advancements, MCA Reborn resident profiles, trust, village buildings, and reciprocity |
| [Casting and combat](CASTING_AND_COMBAT.md) | Precedence, real Iron's cast channels, mana/difficulty scaling, shared recovery, telegraphs, friendly-fire safety, caster movement, and multi-phase encounters |
| [School Tome and recipes](SCHOOL_TOME_AND_RECIPES.md) | Crafting grids for the School Tome and Field Wraps, Inspect/Teach/Field notes controls, `#magicnpcs:spell_focuses`, Guide Tome tag, and held-item gates |
| [Magic schools](schools.md) | Dynamic per-NPC school assignment for Recruits, Villagers, Easy NPC, and CustomNPCs |
| [Mob-friendly spells](mob-friendly-spells.md) | Which Iron's spells work well on mobs, `SUPPORTED` vs `UNSUPPORTED` verdicts, `RecipientPolicy` support rules, and AoE tips |
| [FAQ and troubleshooting](FAQ.md) | Answers to common setup, config, datapack, villager, add-on spell, phased loadout, and modded-AI issues |

## For server owners and pack makers

| Page | What it covers |
|---|---|
| [Commands](COMMANDS.md) | Complete `/magicnpcs` reference for inspection, validation, reconciliation, schools, commissioning, training, trace telemetry, and spell audits |
| [Configuration](CONFIGURATION.md) | Every option in `config/magicnpcs-common.toml`, `<world>/serverconfig/magicnpcs-server.toml`, and `config/magicnpcs-client.toml`, plus `defaultconfigs/` |
| [Compatibility and NPC mods](COMPATIBILITY.md) | Villager Recruits, MCA Reborn, MCA companion bridges, Easy NPC, CustomNPCs-Unofficial (`npc_traits` and scripts), generic adapters, and config-gated NPC mods |
| [Pack authors](PACK_AUTHORS.md) | Datapack paths (`spellcasters/`, `spell_manifests/`, `field_lessons/`, `resident_roles/`), loadout & phase JSON schemas, focus tags, recipe overrides, and NeoForge API events |
| [Loadout examples](loadouts/README.md) | Ready-to-copy templates for vanilla mobs and optional NPC mods, plus cooldown and cast-time tuning |
| [Worked field lesson records](loadouts/examples/worked_lessons.md) | Complete JSON definitions for all eight shipped `field_lessons` records plus tombstone and override rules |
| [Iron's add-ons](compat/irons-addons.md) | 401 built-in audited add-on spells across 12 Iron's add-ons, plus custom spell manifests, capability overrides, namespace trust, and auditing |

## Reference

| Page | What it covers |
|---|---|
| [Iron's spell IDs](irons_spell_ids.md) | Static registry ID list of all 111 verified Iron's spells by school (use `/magicnpcs spells` for the live list in your game) |
