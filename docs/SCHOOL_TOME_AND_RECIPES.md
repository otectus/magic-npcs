# School Tome, Field Wraps, crafting recipes, and spell focuses

Magic NPCs adds two items — the **School Tome** (`magicnpcs:school_tome`) and **Field Wrap** (`magicnpcs:field_wrap`) — and one item tag — **`#magicnpcs:spell_focuses`**. Both items, Field notes, and practical field care work cleanly even when Iron's Spells 'n Spellbooks is absent.

## School Tome (`magicnpcs:school_tome`)

- **Rarity:** Uncommon
- **Max stack size:** `1`
- **Creative tabs:** **Tools & Utilities** (`minecraft:tools_and_utilities`), plus the **CustomNPCs** creative tab (`customnpcs:cnpcs`) when both a supported CustomNPCs build and Iron's Spells 'n Spellbooks are installed.
- **Enable toggle:** `schools.control.itemEnabled` in `<world>/serverconfig/magicnpcs-server.toml` (default `true`).
- **Guide Tome compatibility:** Magic NPCs ships an optional `guidetome:absorb_blocklist` item tag (`data/guidetome/tags/items/absorb_blocklist.json` on 1.20.1; `data/guidetome/tags/item/absorb_blocklist.json` on 1.21.1) so Guide Tome does not absorb `magicnpcs:school_tome`.

### Crafting recipes

Magic NPCs ships two mutually exclusive conditional shaped recipes so the School Tome is craftable in survival whether Iron's Spells 'n Spellbooks is installed or not:

#### With Iron's Spells 'n Spellbooks (`magicnpcs:school_tome_irons`)

Active when `irons_spellbooks` is loaded and both `irons_spellbooks:arcane_essence` and `irons_spellbooks:blank_rune` exist:

```text
[       ] [Arcane Essence] [       ]
[Blank Rune] [  Book  ] [Blank Rune]
[       ] [Arcane Essence] [       ]
```

- **Ingredients:** `1x minecraft:book`, `2x irons_spellbooks:arcane_essence`, `2x irons_spellbooks:blank_rune`.

#### Vanilla fallback (`magicnpcs:school_tome`)

Active when Iron's Spells 'n Spellbooks (or its reagents) is absent:

```text
[             ] [Amethyst Shard] [             ]
[Lapis Lazuli ] [     Book     ] [Lapis Lazuli ]
[             ] [Amethyst Shard] [             ]
```

- **Ingredients:** `1x minecraft:book`, `2x minecraft:amethyst_shard`, `2x minecraft:lapis_lazuli`.

### Field Wrap (`magicnpcs:field_wrap`)

- **Max stack size:** `64` (`Tools & Utilities` creative tab)
- **Recipe (`magicnpcs:field_wrap`, shapeless):** `1x #minecraft:wool + 1x minecraft:string → 4x magicnpcs:field_wrap`
- **Use:** Hand 1–6 wraps through the School Tome to any helper equipped with a practical care lesson (*First aid* or *Stop, drop and roll*). Wraps are stored as abstract consumable uses (never withdrawable).

### Using the School Tome

Magic NPCs handles main-hand School Tome clicks on `EntityInteract` and `EntityInteractSpecific` events (coalesced per tick, within 5 blocks) before vanilla villager trading, MCA dialogue/gifts, or Villager Recruits' own GUI/follow interactions consume the click. Offhand Tome clicks pass through untouched. The Tome UI communicates over the `magicnpcs:tome` network protocol (`v1`), enforces a 600-tick session timeout and server-authoritative single-use confirmation previews, supports full keyboard navigation (`Tab` / `Shift+Tab` / Arrow keys / `Enter` / `Escape`), and respects client accessibility settings (`compact`, `highContrast`, `reducedMotion`, `showHints`, `volume`) in `config/magicnpcs-client.toml`.

| Input | Effect |
|---|---|
| **Use in the air** | Opens **Field notes** at your last session page: view known and available lessons, **Study** unknown magical lessons near a lectern or enchanting table (1 Book + 1 Lapis), and toggle **Accept help** (opt-in for ally healing). |
| **Right-click an NPC** | Opens **Inspect**: shows name, role, source, school, equipped lesson & demonstration check mark, wrap supplies, rounded mana/cooldowns, and the highest-priority status reason. |
| **Sneak + Right-click an NPC** | Opens **Teach** directly with the next valid school in configured cycle order highlighted — **no mutations occur until you review the before/after preview and click Confirm** (changed in 0.9.2 from unsafe instant cycling). |
| **Schools / Lessons / Confirm** | Preview up to 4 spells per school, **Stop casting**, **Use default**, **Learn**, **Teach** (1 Paper on completion), **Replace**, **Remove lesson**, **Give wraps**, or **Watch** (1,200t observation window). Press **Back** or **Escape** to cancel safely with zero item cost. |

- Manual assignments set by the Tome stamp the `magicnpcs.school` scoreboard tag (`@e[tag=magicnpcs.school]`), persist across chunk reloads, and outrank any datapack loadout.
- Use `/magicnpcs school auto <targets>` to undo a manual Tome assignment and return an NPC to automatic datapack/school resolution.
- If an NPC belongs to an unsupported or disabled NPC framework build (such as an unpinned CustomNPCs build), Tome mutations are refused safely.

## Spell focuses and held-item requirements

Magic NPCs offers three independent ways to gate casting on held items, plus two ways to equip casters on spawn.

### Global focus gate (`equipment.requireSpellFocus`)

- **Tag:** `#magicnpcs:spell_focuses` (`data/magicnpcs/tags/items/spell_focuses.json` on 1.20.1 Forge; `data/magicnpcs/tags/item/spell_focuses.json` on 1.21.1 NeoForge).
- **Default contents:** Optionally includes `#irons_spellbooks:school_focus` (all Iron's staves and spellbooks when Iron's is installed).
- When `equipment.requireSpellFocus = true`, a caster must hold an item from `#magicnpcs:spell_focuses` in either hand to cast any spell.
- When `schools.schoolAwareFocus = true`, a **school-assigned** caster may also satisfy the gate by holding an item in Iron's per-school tag (`#irons_spellbooks:<school>_focus`), and spawn-with-gear prefers that school's focus tag when populated.

### Per-spell held-item gate (`require_held_item`)

Inside any datapack loadout's `"spells"` array, individual spells can require specific held items even when `equipment.requireSpellFocus` is `false`:

- `require_held_item`: `true` / `false` (default `false`).
- `required_items`: Array of item IDs and/or `#namespace:tag` strings (for example `["irons_spellbooks:pyrium_staff", "#magicnpcs:spell_focuses"]`). If omitted, falls back to `#magicnpcs:spell_focuses`.
- `required_hand`: `"main"`, `"off"`, or `"either"` (default `"either"`).

### Starting gear on spawn

1. **Global focus chance (`equipment.spawnWithGearChance`)** — If > `0.0` and a loadout has no `equipment` block, spawning casters with an empty main hand have this chance to receive a random item from `#magicnpcs:spell_focuses` (or their school's focus tag if `schoolAwareFocus = true`).
2. **Per-loadout `equipment` block** — Grants weighted random `mainhand` and/or `offhand` items once per NPC per loadout (controlled by `chance` and `only_if_empty`). See [Pack authors](PACK_AUTHORS.md) for the full JSON format.
