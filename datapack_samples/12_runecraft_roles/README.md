# 12 — Frontier & Runecraft-Style Roles

Balanced, independently configurable NPC loadouts designed to pair smoothly with **Runecraft RPG**
(Villager Recruits + MCA Reborn + MCA Companions) while remaining 100% usable outside Runecraft.
Files whose target mod is absent are automatically marked `SKIPPED (mod absent)` rather than
failing validation.

## Files

| File | Target | Scope | Notes |
|---|---|---|---|
| `recruit_battlemage.json` | `recruits:recruit` | `allow_training: true` | Balanced fire/arcane battlemage with `global_cast_cooldown: 35` |
| `mca_warden_pyromancer.json` | `mca:male_villager` | `magicnpcs:resident/adult` + `magicnpcs:role/guard` | Role-scoped guard caster (safe with `mca.allowUnscopedLoadouts = false`) |
| `mca_sentry_cryomancer.json` | `mca:female_villager` | `magicnpcs:resident/adult` + `magicnpcs:role/archer` | Role-scoped archer caster with `icicle` + `heal` |
| `frontier_hedge_mage.json` | `minecraft:villager` | `profession: minecraft:cleric` | Vanilla standalone cleric healer (works with zero optional NPC mods) |

## Pairing with MCA: Kingdoms commissioning

When **MCA: Kingdoms** is installed alongside Iron's Spells 'n Spellbooks, settlement leaders with
military-site authority can also commission guards and owned recruits into specific schools using:

```mcfunction
/magicnpcs commission @e[type=recruits:recruit,sort=nearest,limit=1] irons_spellbooks:holy
```

Configure authority level, allowed roles, allowed schools, item cost, and minimum recruit rank under
`[kingdoms]` in `<world>/serverconfig/magicnpcs-server.toml`.
