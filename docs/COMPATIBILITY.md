# Compatibility and NPC integrations

Magic NPCs is designed around strict soft-dependency isolation across both **Forge 1.20.1 (Java 17)** and **NeoForge 1.21.1 (Java 21)**: every integration loads only when its host mod is installed, never bundles third-party jars or assets, and combines safety rules across all applicable adapters (most restrictive wins).

## Iron's Spells 'n Spellbooks and add-ons

- **Supported Iron's ranges:** `[1.20.1-3.15.0, 1.20.1-3.17.0)` on Forge 1.20.1 and `[1.21.1-3.15.0, 1.21.1-3.17.0)` on NeoForge 1.21.1 (compiled against floor `3.15.0`, built-in manifest audited against `3.16.4`, runtime tested through `3.16.5`).
- **Built-in spell manifests:** Covers **111** verified Iron's spells (112 manifest rows including Iron's `none` placeholder) checked against `3.16.4` (`SpellManifest.VERIFIED_AGAINST`) plus **401** empirically audited rows across **12 Iron's add-on namespaces** (383 `CAST`-verified supported + 18 explicit unsafe refusals; see [Iron's add-ons guide](compat/irons-addons.md)).
- **Unlisted / other add-on spells:** Start as `UNVERIFIED` (refused safely without spending mana) until declared via a datapack spell manifest (`data/<ns>/spell_manifests/*.json`), config override (`spells.capabilityOverrides`), namespace trust (`spells.trustedNamespaces`), or `spells.allowUnverifiedSpells = true`. Datapack manifests and config overrides always outrank built-in tables.
- **Standalone without Iron's:** When Iron's is absent, Magic NPCs loads cleanly with spellcasting disabled while the School Tome, Field Wraps, practical field care (*First aid*, *Stop, drop and roll*), and `/magicnpcs training` + `/magicnpcs trace` remain active.

## Compiled and dedicated NPC integrations

### Villager Recruits (`recruits` 1.15.0+, tested on 1.15.2)

- **Adapter priority:** `100` (`RecruitsAdapter`, framework ID `recruits:recruit`).
- **Live ownership proof:** Resolves `AbstractRecruitEntity.getOwner()` live on every interaction so offline, absent, or cleared owners cannot edit or command a recruit.
- **Diplomacy and targeting:** Routes target and ally checks through `AbstractRecruitEntity.shouldAttack(...)`, protecting owners and non-hostile fellow recruits.
- **Command state respect:** Recruits set to passive/flee (`state == 3`) are strictly limited to self-rescue only — never offense or ally excursions.
- **Progression scaling:** Max mana scales by `1 + getXpLevel() * recruits.manaPerLevel`; spell level scales above the loadout floor via `balance.rankLevelPerRank` / `rankLevelMaxBonus`. Crossing `schools.recruits.minRankToCast` triggers automatic re-evaluation.
- **Movement policies (when `"native_attack": "suppress"`):**
  - Moving to a position or holding formation (`getShouldMovePos()`, `isInFormation`, `holdFormation`) → `PINNED` (casts from place).
  - Holding position (`getShouldHoldPos()`) → `ANCHORED` with a `4.0`-block leash around `getHoldPos()` (also satisfies *Wait for an opening* stationary hold checks).
  - Following owner (`getShouldFollow()` / `isFollowing()`) → `ANCHORED` with a `12.0`-block leash around the owner.
- **Shipped loadouts:** `recruit`, `bowman`, `crossbowman`, `captain` (toggled under `[builtinLoadouts]`, all setting `allow_training: true` so commanders may train their own units).
- **Safety guarantee:** Turning `recruits.enabled = false` stops recruits from casting and training, while owner and ally protection stays active.

### MCA Reborn (`mca` 7.7.1+ on Forge 1.20.1 / 7.7.33+ on NeoForge 1.21.1)

Magic NPCs includes a dedicated, isolated MCA Reborn integration (`compat/mca/`, adapter priority `120`, framework ID `mca:resident`), verified against **`7.7.6+1.20.1`** (`forge.net.conczin.mca.*` / `net.conczin.mca.*`) on Forge 1.20.1 and **`7.8.5+1.21.1`** (`neoforge.net.conczin.mca.*` / `net.conczin.mca.*`) on NeoForge 1.21.1.

- **Fresh default & opt-out:** On fresh installs `compat.mca` in `config/magicnpcs-common.toml` defaults `true`; an existing `false` is preserved as a hard opt-out (a deprecated server-side `compat.mca = true` never overrides common `false`). Generic unscoped `mca:*` loadouts additionally require `mca.allowUnscopedLoadouts = true` unless scoped by `profession` or a positive `npc_traits` role predicate.
- **Identity & duty policy:** Verifies actual `VillagerEntityMCA` class, `mca:male_villager`/`mca:female_villager` ID, and `AgeState.ADULT`. Excludes special professions (`mca:outlaw`, `mca:mercenary`, `mca:adventurer`, `mca:cultist`). Blocks training/casting during chores, panic, sleep, riding, trading, dialogue, combat, or recent injury (60t). Always uses `MovementPolicy.PINNED` — never redirects MCA navigation or installs generic self-defense goals.
- **Guard targeting & zombie villager handling:** Reads `MemoryModuleType.ATTACK_TARGET` from `getMCABrain()`, falling back to `mob.getTarget()` only when brain memory is empty and `GuardEnemiesSensor.isGuardEnemy(target, guard)` accepts it. Excludes players, living villagers, pets, surrendered/proxied actors, civilians, and `mca:peaceful` residents. Hostile zombie villagers (both vanilla `ZombieVillager` and MCA `ZombieVillagerEntityMCA`) are accepted as valid guard enemies, excluded from ally protection, and blocked from casting.
- **Six curated resident profiles (`data/<ns>/resident_roles/*.json`):** `healer` (cleric), `herbalist` (farmer), `scholar` (librarian), `smith` (toolsmith/weaponsmith), `warden` (guard), `sentry` (archer).
- **Trust, family, village buildings, and reciprocity:** Read-only heart checks (`F` from MCA config), non-deceased `FamilyTree` spouse/parent/child checks, Library/Armory/Infirmary bonuses, and bounded heart/mood reciprocity. See [Field Lessons & Village Magic](FIELD_LESSONS_AND_VILLAGE_MAGIC.md).
- **Virtual & opt-in `npc_traits`:** `magicnpcs:resident/adult`, `magicnpcs:role/{guard,archer,civilian}`, `magicnpcs:home/{library,infirmary,armory}`, and `magicnpcs:trait/{athletic,left_handed,tough}`.

### Optional MCA Companion Bridges

Each companion bridge is isolated behind runtime mod detection, `MethodHandle` signature probing, and an independent toggle under `[integration]` in `config/magicnpcs-common.toml`:

| Mod & verified versions | Priority | Behavior & fallback |
|---|---|---|
| **MCA: Mob Compatibility** (`mcamobcompat` `0.4.5+1.20.1` / `0.4.5+1.21.1`) | P0 safety | Calls `MobCompatibilityAPI` (`isProxy`, `isSurrendered`, `isCalmlySurrendered`, `isRetaliating`, `isRedeemedCharacter`). Vetoes proxies and protects surrendered truce holders. If installed but unreadable, fails closed by quarantining MCA actors. |
| **MCA: Crime** (`mcacrime` `1.0.6`) | P0 safety | Queries `McaCrimeApi.custody` & `restraints` (`restrained() \|\| tetherId().isPresent() \|\| detentionId().isPresent()`) on the server thread for actors, recipients, and initiators. Never submits law events. If installed but unreadable, fails closed. |
| **MCA: Kingdoms** (`mcakingdoms` `0.7.0`) | P1 authority & commissioning | Queries `KingdomsAuthorityApi.find(server)` (preferring a guard's home-settlement authority via `McaKingdomsApi` with spatial fallback) and requires `canManageMilitarySites()` alongside MCA trust before editing MCA guards (re-checked at commit against `canonicalSettlementId()`). Also powers optional `/magicnpcs commission <school>` and `/magicnpcs commission <targets> <school>` settlement mage commissioning for guards and owned recruits (`[kingdoms]` server config: required authority level, allowed roles, allowed schools, item cost, min recruit rank). Never duplicates recruits or bypasses Recruit ownership. *(Note: `MCAKingdoms` exposes read-only authority and warfare APIs with no public recruit-spawning API, so commissioning operates on existing guards and owned recruits.)* |
| **MCA: Conversations** (`mcaconversations` `2.1.2` / `2.1.2+1.21.1`) | P1 client UX | Registers one client-only `CinematicGuiExtensionSpi` adding category `magicnpcs:instruction` and option `magicnpcs:ask_teacher` ("What could you teach me?") during 1-to-1 dialogue while holding the School Tome, sending a read-only `TeacherHintPacket`. |

### Guide Tome (`guidetome`)

Magic NPCs ships an optional `guidetome:absorb_blocklist` item tag (`data/guidetome/tags/items/absorb_blocklist.json` on 1.20.1; `data/guidetome/tags/item/absorb_blocklist.json` on 1.21.1) listing `magicnpcs:school_tome` so Guide Tome does not absorb the School Tome when installed.

### Easy NPC (`easy_npc` 7.11.0 – <8.0)

Magic NPCs compiles against **Easy NPC: Core** (`easy_npc`, tested on `7.11.0` on Forge 1.20.1 and `7.11.0` & `7.24.0` on NeoForge 1.21.1); the separate `easy_npc_config_ui` module is optional. Both `compat.easynpc` (in `magicnpcs-common.toml`) and `easynpc.enabled` (in `magicnpcs-server.toml`) default `false` so hand-authored Easy NPCs never start casting unexpectedly.

- **Owner and faction safety:** Protects the Easy NPC's owner, same-owner `OwnableEntity` siblings (even while offline), and same-faction entities (when `easynpc.respectFactions = true` and `FactionHandler.isHostile(...)` is `false`). Owner/faction safety stays active even when `easynpc.enabled = false`.
- **Pause and navigation:** Paused NPCs (`EasyNPCPauseHandler.isPaused`) cannot cast either attack or support spells. Under `native_attack: suppress`, `isImmovable()` maps to `PINNED`, and `hasHomePosition()` maps to `ANCHORED` (`6.0`-block leash around home).
- **Level scaling:** Uses Easy NPC progression level (`0`–`60`) with `easynpc.manaPerLevel` (default `0.02`) and global rank spell-level scaling.
- **Entity variant IDs:** Easy NPC registers separate types (`easy_npc:humanoid`, `easy_npc:humanoid_slim`, `easy_npc:villager`, `easy_npc:orc`, `easy_npc:skeleton`, etc. — see [Loadout examples](loadouts/README.md) for the full list).
- **Custom action (`CUSTOM`):** `magicnpcs:cast <spell_id> [level] [self|target]` (for example `magicnpcs:cast irons_spellbooks:heal 2 self`; bare spell IDs default to `irons_spellbooks:`). Unqualified casts aim at the NPC's combat target or fall back to the triggering player (never an ally), and refuse safely if no valid target exists.
- **Dialog conditions:** `magicnpcs:has_school` (optional school ID in `customData`), `magicnpcs:can_cast` (goal present and not paused/blocked), and `magicnpcs:has_mana` (requires at least `value` mana, default `1`).
- **Custom objective:** `magicnpcs:cast_spell` (controlled by `easynpc.useObjective`), attaching the reconciled casting goal at the objective's priority while keeping `hasTravelObjective() = false`.

### CustomNPCs (`1.20.1.20260711` on Forge 1.20.1 / `1.21.1.20241226` on NeoForge 1.21.1)

Magic NPCs reaches CustomNPCs through a version-gated reflective bridge (`CustomNpcsCompat`). Only exact builds listed in `CustomNpcsCompat.SUPPORTED_VERSIONS` (**`1.20.1.20260711`** GBPort Unofficial on Forge 1.20.1; **`1.21.1.20241226`** CustomNPCs-Unofficial on NeoForge 1.21.1) activate; other builds report `PRESENT_UNSUPPORTED` in `/magicnpcs config` and leave CustomNPCs unmanaged across loadouts, schools, Tome, commands, and casts.

- **Opt-in defaults:** `compat.customnpcs = false` in `magicnpcs-common.toml` (gates `customnpcs:*` loadouts) and `schools.customnpcs.enabled = false` in `magicnpcs-server.toml`, while `customnpcs.bridgeEnabled = true` and `customnpcs.scriptGlobalEnabled = true` control the bridge itself.
- **Authored configuration respect:**
  - **Factions & ownership:** Never attacks its owner, same-faction NPCs, or players with `playerStatus == 1` (friendly) when `customnpcs.respectFactions = true`.
  - **Retaliation AI:** NPCs whose retaliate mode is not `fight` (`0`) never cast attack spells.
  - **Dialog pause:** Casting pauses and active casts cancel when a dialog opens (`customnpcs.pauseDuringDialog = true`).
  - **Blocked jobs & roles:** `customnpcs.blockedJobs` (default `["puppet", "builder"]`) and `customnpcs.blockedRoles` (default `[]`) bar matching NPCs from casting.
  - **Movement mapping:** `stationary` (`0`), `path` (`2`), and escort roles (`follower`, `companion`) map to `PINNED`; `wander` (`1`) maps to `ANCHORED` around home using `getWanderingRange()`.
  - **AI-rebuild repair:** When `customnpcs.repairAfterAiRebuild = true`, Magic NPCs queues a reconcile whenever CustomNPCs rebuilds an NPC's goal selectors so injected goals and suppression wrappers are preserved.
  - **Inventory sync:** Held equipment from loadouts/focuses is applied through CustomNPCs' own inventory API so held items are not overwritten on tick.
- **`npc_traits` loadout conditions:** Loadouts targeting `customnpcs:customnpc` can match authored traits under `conditions.npc_traits` (`all_of`, `any_of`, `none_of`) using these trait namespaces:
  - `customnpcs:role/<name>` (`none`, `trader`, `follower`, `bank`, `transporter`, `postman`, `companion`, `dialog`)
  - `customnpcs:job/<name>` (`none`, `bard`, `healer`, `guard`, `item_giver`, `follower`, `spawner`, `conversation`, `chunk_loader`, `puppet`, `builder`, `farmer`)
  - `customnpcs:retaliate/<mode>` (`fight`, `panic`, `avoid`, `none`)
  - `customnpcs:moving/<mode>` (`stationary`, `wander`, `path`)
  - `customnpcs:navigation/<type>` (`ground`, `flying`, `swimming`)
  - `customnpcs:faction/<id>` (numeric faction ID)
- **Script bridge:**
  - **Triggers (`customnpcs.scriptTriggerId`, default `8800`):** Fires on `cast_pre`, `cast_started`, `cast_completed`, `cast_cancelled`, `cast_failed`, and `school_changed` with arguments `(npc, "magicnpcs:v1", signalName, spell, level, target, source, reason, old_school, new_school, mode)`.
  - **Veto handshake (`cast_pre`):** Write `1` or `"1"` to `npc.getTempdata().set("magicnpcs.cancel.v1", 1)` inside `cast_pre` to cancel the cast before mana/cooldown are charged.
  - **Script global (`MagicNPCs`):** Read methods `isCaster(npc)`, `getSchool(npc)`, `getLoadout(npc)`, `getMana(npc)`, `getMaxMana(npc)`, `canCast(npc, spell, level)`, `why(npc)` and mutation methods (when `scriptMutationsEnabled = true`) `setSchool(npc, school)`, `clearSchool(npc)`, `returnToAuto(npc)`, `setCastingSuspended(npc, suspended)`, `cast(npc, spell, level, target)`. Every call returns a `Result` (`getCode()`, `getMessage()`, `getValue()`, `isOk()`) with numeric `ResultCode` values (`0` `OK` .. `15` `UNSUPPORTED_NPC_BUILD`).
  - **Stored-data mailbox:** Write `magicnpcs.request.v1.op`, optional `magicnpcs.request.v1.seq`, and `magicnpcs.request.v1.arg.<school|spell|level|target|suspended>` to `npc.getStoreddata()` and read `magicnpcs.result.v1.code`, `.message`, `.value`, `.seq` on the next update tick.
  - Example NPC loadout ships disabled at `data/magicnpcs/spellcasters/customnpcs_example.json` inside the mod JAR.

## Generic adapters and config-gated NPC mods

These vanilla-based adapters run with zero mod dependencies whenever enabled:

- **`OwnableTeamAdapter`** (`targeting.protectOwners = true`) — Protects owners (by UUID even when offline), same-owner `OwnableEntity` siblings, and shared scoreboard teams (covers Human Companions and tamed-based followers).
- **`RaidAllyAdapter`** (`targeting.protectRaidAllies = true`) — Prevents raiders in the same active `Raid` from hitting each other with attack spells.
- **`SittingPetAdapter`** (`targeting.sittingPetsMayCast = false`) — Prevents sitting `TamableAnimal` companions from casting attack or support spells.

Datapack-only config-gated `[compat]` mods (**Guard Villagers**, **MineColonies**, **Human Companions**, **More Villagers**, **VillagersPlus**) default `false` in `config/magicnpcs-common.toml` and activate datapack loadouts for their entity IDs when toggled `true` (unlike **MCA Reborn**, which has the dedicated compiled integration above and defaults `compat.mca = true`). See [Loadout examples](loadouts/README.md) for templates and caveats.

## Modded mobs and common conflicts

- **Verified modded-mob runtimes (Forge 1.20.1):** Tested against **The Twilight Forest** `4.3.2508` (including `twilightforest:death_tome`), **Mowzie's Mobs** `1.8.2`, **L_Ender's Cataclysm** `3.31`, **Occultism** `1.158.0` / **SmartBrainLib** `1.15`, and **LUMINOUS: BEASTS** `1.2.7`.
- **Odyssey: Myths of Hellas `1.3.0` (dedicated-server caveat):** `com.odyssey.item.PoseidonRelicItem` references client-only `LocalPlayer` during `RegisterEvent`, crashing dedicated and GameTest servers before Magic NPCs loads. Client-only/single-player packs must verify Odyssey separately; Magic NPCs does not claim dedicated-server support for Odyssey `1.3.0`.
- **Attribute caps (`[MANA_CLAMPED]`):** Mods or vanilla attribute caps limiting `irons_spellbooks:max_mana` can clamp high `max_mana` values; install **AttributeFix** or adjust caps in **Apothic Attributes** if needed.
- **Brain-driven mobs (`[BRAIN_AI]`, `[GOAL_NOT_EVALUATED]`):** Mobs driven purely by Minecraft's `Brain` or custom tick loops without running `GoalSelector` (such as some SmartBrainLib / Occultism or custom boss entities) may never tick injected goals. Run `/magicnpcs why <targets>` to check `goal heartbeat` and goal lists.
- **Unrecognized native attack goals:** If `"native_attack": "suppress"` leaves a modded ranged/melee attack running, `/magicnpcs why <targets>` lists `candidate attack goals not matched`. Add the reported class name to `general.suppressibleAttackGoals` or add a regex to `general.attackGoalNamePatterns`.

## Client/server sync and mod removal

- **Server-authoritative:** All casting decisions, cooldowns, mana, targeting, training, and telegraphs run on the server. `magicnpcs-server.toml` syncs automatically to clients on login; School Tome screens communicate over the `magicnpcs:tome` protocol (`v1`); telegraphs broadcast vanilla particles and sounds to nearby clients.
- **Removing Magic NPCs:** Loadouts and lessons live in datapacks, durable field/economy records live in the Overworld `magicnpcs_field` saved data, and per-entity assignments live in persistent entity data and scoreboard tags (`magicnpcs.school`, `magicnpcs.telegraph`). Removing Magic NPCs drops all injected AI goals on next load without breaking world saves (existing `magicnpcs:school_tome` and `magicnpcs:field_wrap` items become missing items on removal).
