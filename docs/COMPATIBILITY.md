# Compatibility and NPC integrations

Magic NPCs is designed around strict soft-dependency isolation: every integration loads only when its host mod is installed, never bundles third-party jars or assets, and combines safety rules across all applicable adapters (most restrictive wins).

## Iron's Spells 'n Spellbooks and add-ons

- **Supported Iron's range:** `[1.20.1-3.15.0, 1.20.1-3.17.0)`.
- **Built-in spell manifest:** Covers **111** verified Iron's spells checked against **`1.20.1-3.16.4`** (`SpellManifest.VERIFIED_AGAINST`), reconciled against the live registry on server startup.
- **Iron's add-on spells:** Start as `UNVERIFIED` (refused safely without spending mana) until declared via a datapack spell manifest (`data/<ns>/spell_manifests/*.json`), config override (`spells.capabilityOverrides`), namespace trust (`spells.trustedNamespaces`), or `spells.allowUnverifiedSpells = true`. See [Iron's add-ons guide](compat/irons-addons.md).

## Compiled NPC integrations

### Villager Recruits (`recruits` 1.15.0+)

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

### MCA Reborn (`mca` 7.7.5+1.20.1)

Magic NPCs 0.9.2 adds a dedicated, isolated MCA Reborn integration (`compat/mca/`, adapter priority `120`, framework ID `mca:resident`) probed against the Forge 7.7.5+1.20.1 package layout (`forge.net.conczin.mca.*` / `net.conczin.mca.*`).

- **Fresh default & opt-out:** On fresh installs `compat.mca` in `config/magicnpcs-common.toml` defaults `true`; an existing `false` is preserved as a hard opt-out (a deprecated server-side `compat.mca = true` never overrides common `false`). Generic unscoped `mca:*` loadouts additionally require `mca.allowUnscopedLoadouts = true` unless scoped by `profession` or a positive `npc_traits` role predicate.
- **Identity & duty policy:** Verifies actual `VillagerEntityMCA` class, `mca:male_villager`/`mca:female_villager` ID, and `AgeState.ADULT`. Excludes special professions (`mca:outlaw`, `mca:mercenary`, `mca:adventurer`, `mca:cultist`). Blocks training/casting during chores, panic, sleep, riding, trading, dialogue, combat, or recent injury (60t). Always uses `MovementPolicy.PINNED` — never redirects MCA navigation or installs generic self-defense goals.
- **Guard targeting:** Reads `MemoryModuleType.ATTACK_TARGET` from `getMCABrain()`, falling back to `mob.getTarget()` only when brain memory is empty and `GuardEnemiesSensor.isGuardEnemy(target, guard)` accepts it. Excludes players, villagers, pets, surrendered/proxied actors, civilians, and `mca:peaceful` residents.
- **Six curated resident profiles (`data/<ns>/resident_roles/*.json`):** `healer` (cleric), `herbalist` (farmer), `scholar` (librarian), `smith` (toolsmith/weaponsmith), `warden` (guard), `sentry` (archer).
- **Trust, family, village buildings, and reciprocity:** Read-only heart checks (`F` from MCA config), non-deceased `FamilyTree` spouse/parent/child checks, Library/Armory/Infirmary bonuses, and bounded heart/mood reciprocity. See [Field Lessons & Village Magic](FIELD_LESSONS_AND_VILLAGE_MAGIC.md).
- **Virtual & opt-in `npc_traits`:** `magicnpcs:resident/adult`, `magicnpcs:role/{guard,archer,civilian}`, `magicnpcs:home/{library,infirmary,armory}`, and `magicnpcs:trait/{athletic,left_handed,tough}`.

### Optional Runecraft Companion Bridges

Each companion bridge is isolated behind runtime mod detection, `MethodHandle` signature probing, and an independent toggle under `[integration]` in `config/magicnpcs-common.toml`:

| Mod & verified version | Priority | Behavior & fallback |
|---|---|---|
| **MCA: Mob Compatibility** (`mcamobcompat` `0.4.3+1.20.1`) | P0 safety | Calls `MobCompatibilityAPI` (`isProxy`, `isSurrendered`, `isCalmlySurrendered`, `isRetaliating`, `isRedeemedCharacter`). Vetoes proxies and protects surrendered truce holders. If installed but unreadable, fails closed by quarantining MCA actors. |
| **MCA: Crime** (`mcacrime` `1.0.1`) | P0 safety | Queries `McaCrimeApi.custody` & `restraints` (`restrained() \|\| tetherId().isPresent() \|\| detentionId().isPresent()`) on the server thread for actors, recipients, and initiators. Never submits law events. If installed but unreadable, fails closed. |
| **MCA: Kingdoms** (`mcakingdoms` `0.6.0`) | P1 authority | Queries `KingdomsAuthorityApi.find(server).authorityAt(...)` inside governed settlements and requires `canManageMilitarySites()` alongside MCA trust before editing MCA guards (re-checked at commit against `canonicalSettlementId()`). Refuses guard edits if enabled-but-unready; falls back to base trust if explicitly disabled. |
| **MCA: Activities** (`mcaactivities` `0.1.0` / `0.1.1`) | P1 schedule | Registers one `ExternalScheduleProvider` returning `message.magicnpcs.busy.training` during active field care or instruction leases, preventing conflicting invitations. |
| **MCA: Conversations** (`mcaconversations` `2.1.0`) | P1 client UX | Registers one client-only `CinematicGuiExtensionSpi` adding category `magicnpcs:instruction` and option `magicnpcs:ask_teacher` ("What could you teach me?") during 1-to-1 dialogue while holding the School Tome, sending a read-only `TeacherHintPacket`. |

### Runecraft RPG Pack Maintainer Notes (C04)

Magic NPCs ships with zero runtime dependency on Runecraft RPG. For Runecraft pack maintainers integrating **Magic NPCs 0.9.2** into the pack repository:

1. **Artifact reference:** Update the pack manifest to the published `magicnpcs` `0.9.2` JAR (remove any older local test JAR before testing).
2. **MCA opt-in:** In `overrides/config/magicnpcs-common.toml`, set `[compat] mca = true` to enable the new MCA Reborn village magic and mentorship features while keeping other pack-specific `false` switches intact.
3. **FTB Quests & Runecraft Core quest copy:** Keep item task `5DE07DB5B93C14E0` in `overrides/config/ftbquests/quests/chapters/c08_folk.snbt` and update `rcquests.q.c08_folk.battle_mages.guide` in `RunecraftCore` (`builtin_packs/lutum/assets/rcquests/lang/en_us.json` generator source) to:
   > Craft a School Tome and use it on a recruit you’ve hired. Choose Schools to see what they can learn. Sneak and use the Tome to go straight to teaching. Pick Stop casting if you want them to put their magic aside.
4. **Guide Tome & Add-on Manifests:** Keep existing Guide Tome exclusions for `magicnpcs:school_tome` and keep the 9 Lutum `spell_manifests/*.json` files inside `runecraftcore` (Magic NPCs does not bundle third-party add-on manifests).

### Easy NPC (`easy_npc` 7.11.0 – <8.0)

Magic NPCs compiles against **Easy NPC: Core** (`easy_npc`); the separate `easy_npc_config_ui` module is optional. Both `compat.easynpc` (in `magicnpcs-common.toml`) and `easynpc.enabled` (in `magicnpcs-server.toml`) default `false` so hand-authored Easy NPCs never start casting unexpectedly.

- **Owner and faction safety:** Protects the Easy NPC's owner, same-owner `OwnableEntity` siblings (even while offline), and same-faction entities (when `easynpc.respectFactions = true` and `FactionHandler.isHostile(...)` is `false`). Owner/faction safety stays active even when `easynpc.enabled = false`.
- **Pause and navigation:** Paused NPCs (`EasyNPCPauseHandler.isPaused`) cannot cast either attack or support spells. Under `native_attack: suppress`, `isImmovable()` maps to `PINNED`, and `hasHomePosition()` maps to `ANCHORED` (`6.0`-block leash around home).
- **Level scaling:** Uses Easy NPC progression level (`0`–`60`) with `easynpc.manaPerLevel` (default `0.02`) and global rank spell-level scaling.
- **Entity variant IDs:** Easy NPC registers separate types (`easy_npc:humanoid`, `easy_npc:humanoid_slim`, `easy_npc:villager`, `easy_npc:orc`, `easy_npc:skeleton`, etc. — see [Loadout examples](loadouts/README.md) for the full list).
- **Custom action (`CUSTOM`):** `magicnpcs:cast <spell_id> [level] [self|target]` (for example `magicnpcs:cast irons_spellbooks:heal 2 self`; bare spell IDs default to `irons_spellbooks:`). Unqualified casts aim at the NPC's combat target or fall back to the triggering player (never an ally), and refuse safely if no valid target exists.
- **Dialog conditions:** `magicnpcs:has_school` (optional school ID in `customData`), `magicnpcs:can_cast` (goal present and not paused/blocked), and `magicnpcs:has_mana` (requires at least `value` mana, default `1`).
- **Custom objective:** `magicnpcs:cast_spell` (controlled by `easynpc.useObjective`), attaching the reconciled casting goal at the objective's priority while keeping `hasTravelObjective() = false`.

### CustomNPCs (GBPort Unofficial `1.20.1.20260711`)

Magic NPCs reaches CustomNPCs through a version-gated reflective bridge (`CustomNpcsCompat`). Only exact builds listed in `CustomNpcsCompat.SUPPORTED_VERSIONS` (`1.20.1.20260711`) activate; other builds report `PRESENT_UNSUPPORTED` in `/magicnpcs config` and leave CustomNPCs unmanaged across loadouts, schools, Tome, commands, and casts.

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

Config-gated `[compat]` mods (**Guard Villagers**, **MCA Reborn**, **MineColonies**, **Human Companions**, **More Villagers**, **VillagersPlus**) enable datapack loadouts for their entity IDs when toggled `true` in `config/magicnpcs-common.toml`. See [Loadout examples](loadouts/README.md) for templates and caveats.

## Modded mobs and common conflicts

- **Attribute caps (`[MANA_CLAMPED]`):** Mods or vanilla attribute caps limiting `irons_spellbooks:max_mana` can clamp high `max_mana` values; install **AttributeFix** or adjust caps in **Apothic Attributes** if needed.
- **Brain-driven mobs (`[BRAIN_AI]`, `[GOAL_NOT_EVALUATED]`):** Mobs driven purely by Minecraft's `Brain` or custom tick loops without running `GoalSelector` (such as some SmartBrainLib / Occultism or custom boss entities) may never tick injected goals. Run `/magicnpcs why <targets>` to check `goal heartbeat` and goal lists.
- **Unrecognized native attack goals:** If `"native_attack": "suppress"` leaves a modded ranged/melee attack running, `/magicnpcs why <targets>` lists `candidate attack goals not matched`. Add the reported class name to `general.suppressibleAttackGoals` or add a regex to `general.attackGoalNamePatterns`.

## Client/server sync and mod removal

- **Server-authoritative:** All casting decisions, cooldowns, mana, targeting, and telegraphs run on the server. `magicnpcs-server.toml` syncs automatically to clients on login; telegraphs broadcast vanilla particles and sounds to nearby clients.
- **Removing Magic NPCs:** Loadouts and spells live in datapacks and Forge entity `ForgeData`/scoreboard tags (`magicnpcs.school`, `magicnpcs.telegraph`). Removing Magic NPCs drops all injected AI goals on next load without breaking world saves (existing School Tome items become missing items on removal).
