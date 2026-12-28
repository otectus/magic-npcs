# Field Lessons and Village Magic

Magic NPCs provides a survival-first loop for inspecting, mentoring, supplying, and training
allies across standalone worlds, Iron's Spells 'n Spellbooks, Villager Recruits, and MCA Reborn.

## Quick Start

1. **Craft a School Tome** (`magicnpcs:school_tome`):
   - With Iron's Spellbooks: Book ringed by Arcane Essence and Blank Runes (`magicnpcs:school_tome_irons`).
   - Standalone (no Iron's): Book ringed by Amethyst Shards and Lapis Lazuli (`magicnpcs:school_tome`).
2. **Craft Field Wraps** (`magicnpcs:field_wrap`):
   - Shapeless: `1 #minecraft:wool + 1 minecraft:string → 4 Field Wraps`.
3. **Use the Tome**:
   - **Use in the air**: Open **Field notes** (view known & available lessons, study at a lectern/enchanting table, toggle **Accept help**).
   - **Use on an NPC**: Open **Inspect** (see role, source, school, lesson, supplies, mana, cooldown, and the clearest status reason).
   - **Sneak + use on an NPC**: Jump straight to **Teach** with the next valid school highlighted — nothing mutates until you review and click **Confirm**.

## The Eight Shipped Field Lessons

All players start knowing the two practical lessons (**First aid** and **Stop, drop and roll**).
The six magical lessons require Iron's Spellbooks and can be learned from willing teachers, by
**Watching** an eligible caster within 16 blocks, or by **Studying** at a vanilla lectern or
enchanting table (1 Book + 1 Lapis Lazuli, waived in Creative).

| Lesson ID | Title | Type | Trigger & Behavior | Cooldown |
|---|---|---|---|---|
| `magicnpcs:dress_wounds` | First aid | Practical | Calm wounded self/ally ≤50% HP (no damage in 60t), ≤4 blocks; spends 1 wrap for 4 HP (5 HP with MCA Infirmary). | 600t |
| `magicnpcs:put_out_flames` | Stop, drop and roll | Practical | Burning self/ally outside lava/fire block, ≤5 blocks; spends 1 wrap to extinguish flames. | 200t |
| `magicnpcs:second_wind` | Save a little mana | Magical (`heal`) | Reserves one Heal's mana while >40% HP against discretionary attacks; priority self Heal ≤40% HP. | 600t |
| `magicnpcs:bark_guard` | Brace for a blow | Magical (`oakskin`) | Self Oakskin at ≤75% HP after living damage within 60t when Oakskin is absent. | 1,800t |
| `magicnpcs:helping_hand` | Lend a hand | Magical (`blessing_of_life`) | Entity-bound Blessing of Life on pursued eligible ally ≤65% HP within 2–8 blocks (emergency ≤25% always active). | 600t |
| `magicnpcs:clear_shot` | Wait for an opening | Magical (`magic_missile`) | Stationary ≥4t or holding position; 5–16 blocks, ≥1.5 clearance, 10t tell, two clear checks ≥4t apart. | 100t |
| `magicnpcs:mark_threat` | Light the way | Magical (`guiding_bolt`) | Hostile targeting a protected ally other than self; 5–18 blocks, 1.5 clearance, 12t tell. | 240t |
| `magicnpcs:cold_retreat` | Cover the retreat | Magical (`icicle`) | Self ≤60% HP with a pursuer targeting self; 4–12 blocks, 1.5 clearance, 8t tell. | 140t |

Teaching any lesson to a helper takes 40 ticks (configurable via `field.teachTicks`) and consumes **1 Paper** only on completion (waived in Creative). Removing a lesson is free with confirmation. Once a helper succeeds with its equipped lesson, it is marked **demonstrated** (stitched check mark) and the helper can pass that subject on.

All player lesson knowledge, Accept help opt-in, equipped lessons, wrap supplies, edit locks, and helper economy state persist durably in the Overworld `magicnpcs_field` saved data. Operators can inspect and validate training state with `/magicnpcs training inspect <targets>`, `/magicnpcs training validate`, `/magicnpcs training stats`, and `/magicnpcs training unlock <target>`.

## Field Advancements

Magic NPCs ships six survival advancements (plus automatic recipe unlocks for the School Tome and Field Wrap):

| Advancement ID | Title | How to earn |
|---|---|---|
| `magicnpcs:field/root` | Field notes | Craft or obtain a School Tome. |
| `magicnpcs:field/supply` | Packed and ready | Supply Field Wraps to a trained helper. |
| `magicnpcs:field/learn` | A lesson learned | Learn a new magical field lesson via mentorship, study, or Watch *(requires Iron's)*. |
| `magicnpcs:field/teach` | Pass it on | Teach a field lesson to an eligible helper. |
| `magicnpcs:field/rescue` | Just in time | Witness a helper you trained restore health or extinguish fire nearby. |
| `magicnpcs:field/defend` | A clear shot | Witness a defender you trained land a tactical spell against a hostile nearby *(requires Iron's)*. |

## MCA Reborn Village Profiles

When **MCA Reborn** (`7.7.1+`, verified on `7.7.6+1.20.1` on Forge 1.20.1; `7.7.33+`, verified on `7.8.5+1.21.1` on NeoForge 1.21.1) is installed and `compat.mca = true` in `config/magicnpcs-common.toml`:

| Role (`data/<ns>/resident_roles/`) | Profession | Base Chance | Economy | Subjects Offered |
|---|---|---|---|---|
| `healer` | `minecraft:cleric` | 50% | 90 mana, regen 3 | First aid, Save a little mana, Lend a hand |
| `herbalist` | `minecraft:farmer` | 50% | 60 mana, regen 2 | First aid, Brace for a blow |
| `scholar` | `minecraft:librarian` | 0% | Teacher | Save a little mana, Lend a hand, Wait for an opening |
| `smith` | `toolsmith`, `weaponsmith` | 0% | Teacher | Stop, drop and roll, Brace for a blow (+ Wait for an opening with Armory) |
| `warden` | `mca:guard` | 25% | 80 mana, regen 3 | Wait for an opening, Light the way |
| `sentry` | `mca:archer` | 25% | 70 mana, regen 3 | Wait for an opening, Cover the retreat |

- **Trust:** Practical advice requires nonnegative hearts; magical instruction requires `ceil(F/2)` hearts (or immediate non-deceased family); editing a resident requires `F` hearts (or immediate family); editing a guard requires `F` hearts even for family (and `canManageMilitarySites()` inside governed **MCA: Kingdoms** settlements).
- **Settlement Mage Commissioning (MCA: Kingdoms):** Authorized settlement leaders can also commission eligible MCA guards, archers, and owned Villager Recruits into an allowed school using `/magicnpcs commission <school>` (crosshair target within 5 blocks) or `/magicnpcs commission <targets> <school>` (configured under `[kingdoms]` in `magicnpcs-server.toml`).
- **Village Buildings:** Library cuts learn time from 60t to 40t; Armory teaches smiths *Wait for an opening*; Infirmary boosts co-resident First aid to 5 HP and cleric Blessing threshold from 50% to 60%.
- **Reciprocity:** First new magical subject learned from an MCA teacher grants `+2` hearts (max 2 per 24,000 ticks globally and 1 per teacher per 24,000 ticks); first verified neighbor rescue in 24,000 ticks grants `+1` mood to the helper.
