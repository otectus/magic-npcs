# Changelog

All notable changes to Magic NPCs are documented here. Versions follow
`MAJOR.MINOR.PATCH`.

## [1.0.0] — 2026-12-25 — Dual-Loader Parity (Forge 1.20.1 & NeoForge 1.21.1) & MCA: Kingdoms Commissioning

First 1.0.0 stable release bringing full **Forge 1.20.1 (Java 17)** and native **NeoForge 1.21.1 (Java 21)** feature, schema, config, localization, add-on manifest, and runtime verification parity, plus optional **MCA: Kingdoms** settlement mage commissioning and Runecraft-ready balanced role samples.

### Added

- **Native NeoForge 1.21.1 Full Parity (`neoforge-1.21.1/`, Java 21, NeoForge 21.1.268).** Ships native ModDevGradle builds with `CustomPacketPayload` + `StreamCodec` networking, `ModConfigSpec`, `SavedData.Factory` with `HolderLookup.Provider`, singular 1.21.1 datapack folders (`recipe/`, `advancement/`, `tags/item/`, `pack_format: 48`), all `0.9.4` casting/performance/phased-encounter/telemetry/add-on-manifest systems, and all optional integrations (`Iron's 3.15.0–3.16.5`, `MCA Reborn 7.8.5+1.21.1`, `Villager Recruits 1.15.2`, `Easy NPC 7.11.0/7.24.0`, `CustomNPCs-Unofficial 1.21.1.20241226`, and all five Runecraft MCA companions).
- **Automated Dual-Loader Parity Verification (`tools/check_loader_parity.py`).** Audits version metadata, all 140 config keys, all 334 localization keys, all 35 documented commands, shipped `field_lessons`, `resident_roles`, `spellcasters`, all 12 `builtin_addon_manifests/*.json`, all 112 Iron's `SpellManifest` rows, datapack schema classes, all 12 `datapack_samples/` (`pack_format` 15 vs 48), public API classes, unit test suites, and GameTest coverage across both loaders.
- **Optional MCA: Kingdoms Settlement Mage Commissioning (`/magicnpcs commission <targets> <school>`).**
  - Lets players with verified live `SettlementAuthorityView` authority (`MILITARY_SITES`, `LOCAL`, or `REALM`) and optional role/school/rank/item-cost rules (`[kingdoms]` server config) commission eligible MCA guards/archers and owned Villager Recruits into a configured magic school without bypassing MCA trust, Recruit live ownership, `allow_training`, edit locks, or custody checks.
  - Exposes `"mage_commissioning"` capability on `KingdomsBridge` and remains fully dormant when MCA: Kingdoms is absent or `integration.kingdoms = false`.
- **Balanced Runecraft & Standalone Role Sample (`datapack_samples/12_runecraft_roles/`).** Four ready-to-drop loadouts (`recruit_battlemage`, `mca_warden_pyromancer`, `mca_sentry_cryomancer`, `frontier_hedge_mage`) using `global_cast_cooldown`, `allow_training: true`, role-scoped `npc_traits`, and `native_attack: yield`/`coexist`.

## [0.9.4] — 2026-12-25 — Casting cadence, performance, phased encounters, and verified add-on coverage

A stability, performance, and pack-authoring maintenance baseline addressing community feedback on
0.6 → 0.9.x multi-spell cast cadence, server tick cost, half-health phased offensive encounters,
diagnostics, and out-of-the-box Iron's add-on spell support.

### Added

- **Opt-in shared per-caster recovery floor (`balance.globalCastCooldownTicks` & per-loadout `global_cast_cooldown`).** Spaces consecutive casts across *different* spells on high-regen multi-spell loadouts without weakening per-spell cooldowns (default `0` for full backward compatibility; persisted durably in `magicnpcs_field`; enforced uniformly across AI and detached/scripted casts; phase > loadout > server config precedence).
- **Bounded opt-in casting telemetry & `/magicnpcs trace <on|off|status|recent|clear>`.** Always-on lock-free atomic counters plus an opt-in 512-event ring buffer and 2,048-tick MSPT percentile sampler (`mean`, `p50`, `p95`, `p99`, `max`), per-caster/per-spell cadence stats, LineOfFire scan counts, and economy dirty-write counts with zero normal-server log spam.
- **Per-spell runtime exception backoff (`[SPELL_ERROR_BACKOFF]`).** Isolates a repeatedly throwing add-on spell on a bounded exponential backoff (`40t → 80t → 160t → 320t → 600t` cap) without disabling the caster's other spells, cleared automatically on successful completion.
- **First-class phased offensive encounters (`self_hp_at_or_above`, `target_hp_at_or_above`, optional declarative `phases`).**
  - Adds backward-compatible inverse health predicates (`self_hp_at_or_above`, `target_hp_at_or_above`) with parse-time contradictory-range rejection (`CONTRADICTORY_HP_RANGE`) while keeping the out-of-combat support anti-loop floor intact.
  - Adds optional declarative `"phases"` (`id`, `priority`, `condition`, `once`, `hysteresis`, `cooldown_multiplier`, `global_cast_cooldown`) and per-spell `"phase"` tags with deterministic priority + declaration-order resolution. Phase transitions never interrupt active casts and never reset mana or active cooldowns.
  - Ships standalone runnable sample [`datapack_samples/11_phased_boss/`](datapack_samples/11_phased_boss/README.md) and a 0.6 → 0.9.4 migration guide in [`docs/CASTING_AND_COMBAT.md`](docs/CASTING_AND_COMBAT.md).
- **Shipped verified built-in add-on spell manifests (`BuiltinAddonManifests`, 401 rows across 12 add-ons).** Empirically audited via real in-game `RESOLVE` and `CAST` runs on Iron's `1.20.1-3.16.4` for `iss_elden_ring` (33), `aether_spellbooks` (16 supported / 1 `PLAYER_ONLY`), `dnmmod` (25 / 1 `SPECIAL_PREPARATION`), `eclipse_arcana` (116 / 6 unsafe), `gtbcs_geomancy_plus` (12 / 1 `UTILITY_NON_COMBAT`), `somakespells` (69 / 3 unsafe), `iss_magicfromtheeast` (21 / 1 `SPECIAL_PREPARATION`), `xzcnox_spell_extension` 1.0.0 (20), `traveloptics` (47 / 5 unsafe), `darkdoppelganger` (2), `wizardshelp` (9), and `dacxirons` (13). Evaluated strictly at Tier 3 so `spells.capabilityOverrides` (Tier 1) and datapack `data/<ns>/spell_manifests/*.json` (Tier 2) always win, verified unsafe spells stay refused even under `trustedNamespaces`, and unlisted spells remain `UNVERIFIED` by default.

### Changed

- **Hot-path performance & bounded server work.**
  - Added same-tick geometry-aware `LineOfFire` scan caching, tightened `TARGET_BLAST`/`CASTER_AOE` search boxes, hoisted `MobCompatHook` lookup out of per-entity predicates, and moved non-effect intermediate `LONG`/`CONTINUOUS` channel corridor checks to a 4-tick cadence while keeping full live corridor checks on initial admission and every `enterEffect()` release tick (`-64%` to `-68%` `LineOfFire` scans on 40-block multi-spell arenas).
  - Eliminated per-10-tick `goalSelector` linear scans on non-managed/reconciled mobs in `IronsSpellcasterHandler.onLivingTick` and avoided calling `SavedData.setDirty()` on unchanged mana snapshots (`-62%` to `-91%` dirty writes; 20-caster Death Tome soak p99 MSPT reduced from `51.98 ms` to `35.46 ms`).
  - Added zero-allocation `NpcAdapters.resolve` fast path for 0/1 matching adapters and guarded `onConfigReload` with `srv.isRunning() && !srv.isStopped()`.
- **Actionable diagnostics across commands & School Tome.**
  - `/magicnpcs validate`, `/magicnpcs why`, and `/magicnpcs loadout` now explicitly diagnose legacy offensive `role: "support"` entries as `[INVALID_SUPPORT_ROLE]` with 0.6 → 0.9.4 migration guidance, group repeated spell issues cleanly, show active encounter phases, `[PHASE_INACTIVE]`, `[SHARED_COOLDOWN]`, `[SPELL_ERROR_BACKOFF]`, `[FILTERED_BY_CONFIG]`, and per-spell capability + provenance.
  - `/magicnpcs spells` adds capability and `[FILTERED_BY_CONFIG]` status; `/magicnpcs school pool <school>` prints a grouped drop-reason breakdown; `/magicnpcs config` reports built-in add-on manifest totals and `globalCastCooldownTicks`; School Tome Inspect reflects shared/guard recovery via `longestRelevantCooldown` and surfaces `message.magicnpcs.no_spells` when a school or loadout yields no castable spells.

### Fixed

- **Fixed `/magicnpcs audit spells ... cast` dummy self-cancellation and report filename collisions.** `SpellAuditRun` previously set `NoAI` on its audit caster dummy (causing `MobCastSession`'s live safety continuation check to cancel casts on tick 1 as `CASTER_UNAVAILABLE`) and used second-precision timestamps without namespace/mode slugs (causing consecutive fast audits to overwrite each other's reports). Both are fixed and `NoGravity` is enabled on audit dummies for reliable line-of-sight geometry.

## [0.9.3] — 2026-12-23 — MCA 7.7.6+ compatibility, mutual Activities coordination, and manifest reload fixes

A compatibility and reliability patch tightening MCA Reborn 7.7.1+ / 7.7.6+ support, adding
bidirectional MCA: Activities coordination and zero-allocation activity markers, reconciling
datapack spell manifests with immediate `/reload` cache invalidation, and fixing hostile MCA
zombie villager targeting.

### Added

- **Bidirectional MCA: Activities coordination & lightweight activity markers.**
  - Residents participating in an active **MCA: Activities** session (detected via `mcaactivities:active` in `PersistentData` or `McaActivitiesApi.isEntityInActivity(UUID)`) now yield cleanly during field training and calm support, while emergency combat defense and fire self-extinguish are never blocked.
  - Magic NPCs' `ExternalScheduleProvider` now also reports active spell casts and channelling (`message.magicnpcs.busy.casting`, *"In the middle of casting a spell"*) alongside training and field care.
  - Publishes zero-dependency `magicnpcs:busy` and `magicnpcs:casting` `PersistentData` markers while leases or spell casts are active — without allocating `ForgeData` on untouched entities — and clears them on release, expiration, cast end, death, zombie conversion, unload, level unload, server stop, and stale-marker load scrub.
- **Datapack spell manifest reconciliation & `/magicnpcs config` status.** Reconciles loaded `data/<ns>/spell_manifests/*.json` entries against the live spell registry on startup and on every `/reload`, logging a concise once-per-reload summary (with a sample of up to 10 absent/unregistered spell IDs while keeping them filtered out) and adding a `datapack manifests` row to `/magicnpcs config`.
- **Guide Tome compatibility tag.** Adds an optional `magicnpcs:school_tome` entry to `data/guidetome/tags/items/absorb_blocklist.json` so Guide Tome does not absorb the School Tome when installed.

### Changed

- **MCA Reborn dependency floor & companion runtime targets.** Tightened the optional `mca` dependency range in `META-INF/mods.toml` from `[7.0,)` to `[7.7.1,)` (since 7.6.x lacks `forge.net.conczin.mca`), updated runtime verification to **MCA Reborn 7.7.6+1.20.1**, and updated optional sibling companion runtime resolution to `mcamobcompat` `0.4.5+1.20.1`, `mcacrime` `1.0.6`, `mcakingdoms` `0.6.2`, `mcaconversations` `2.1.2`, and `mcaactivities` `0.2.1` (with automatic latest-jar fallback).

### Fixed

- **MCA zombie villager ally/enemy classification.** `McaAdapter.isAlly` and `McaResidentView.isGuardEnemy` previously matched all MCA entities indiscriminately, treating hostile `ZombieVillagerEntityMCA` mobs as protected allies and rejecting them as guard targets. Living `VillagerEntityMCA` residents remain protected while both vanilla `ZombieVillager` and MCA `ZombieVillagerEntityMCA` are excluded from allies and accepted as valid guard enemies (while MCA zombie villagers remain claimed by `McaAdapter` and blocked from casting).
- **Immediate datapack spell manifest reload invalidation.** Reloading datapacks (`/reload`) or stopping a server now immediately invalidates cached Iron's registry path indexes (`IronsBridge`), school spell pools (`SchoolSpellPool`), and resolved plan cache generations (`ResolvedPlanFactory`), so added, modified, or removed `spell_manifests/*.json` files take effect without restarting.

## [0.9.2] — 2026-12-20 — Field lessons and village magic

A major feature, integration, and architecture release delivering a complete survival loop for
inspecting and training allies, dedicated **MCA Reborn 7.7.5+1.20.1** village magic and mentorship,
hardened **Villager Recruits** ownership and order rules, optional **Runecraft companion bridges**,
a unified casting pipeline with verified ally/self recipient binding, durable economy persistence,
and standalone operation without Iron's Spellbooks.

### Added

- **Overhauled School Tome UI & Wire Protocol (`magicnpcs:tome` v1).** Right-click an NPC to open **Inspect**, sneak-right-click to open **Teach** directly with the next valid school highlighted (no accidental mutation on click), or use in the air to open **Field notes**. Features a centered 288×190 nine-sliced parchment screen (`panel.png`), automatic compact layout, high-contrast and reduced-motion accessibility modes, full keyboard navigation (Tab/Shift+Tab/Arrows/Enter/Escape), server-authoritative single-use before/after confirmation previews, and bounded packets (16 KiB S2C, 512 B C2S, 8 reads / 2 mutations per 20 ticks).
- **Field Wrap (`magicnpcs:field_wrap`) & Practical Field Care.** New stack-64 consumable supply crafted shapelessly from `#minecraft:wool` + `minecraft:string` → 4 wraps (available even without Iron's Spellbooks). Hand 1–6 wraps through the Tome to helpers equipped with practical lessons; helpers check on a staggered 20-tick cadence, play a 10-tick bandaging tell, spend 1 wrap at effect entry (refunding on canceled vanilla heal events), apply a 200-tick shared recipient care cooldown, and mark the lesson demonstrated on first success.
- **Eight Data-Driven Field Lessons (`data/<ns>/field_lessons/*.json`).**
  - Practical (known by all players from the start, Iron's-free): **First aid** (`dress_wounds`), **Stop, drop and roll** (`put_out_flames`).
  - Magical (Iron's-backed, learned via mentorship, Watch observation within 16 blocks, or independent study at a lectern/enchanting table for 1 book + 1 lapis): **Save a little mana** (`second_wind`), **Brace for a blow** (`bark_guard`), **Lend a hand** (`helping_hand`), **Wait for an opening** (`clear_shot`), **Light the way** (`mark_threat`), **Cover the retreat** (`cold_retreat`).
- **Dedicated MCA Reborn 7.7.5+1.20.1 Integration & Six Curated Resident Roles (`data/<ns>/resident_roles/*.json`).**
  - Six built-in MCA profiles (`healer`, `herbalist`, `scholar`, `smith`, `warden`, `sentry`) using stable UUID+role eligibility draws (`min(role.chance, schools.villagers.casterChance)`), resident-only triggers (`wounded_self` @ 45%, `injured_recently` @ 70%), and defender 100-tick shared offensive recovery.
  - Strictly verifies adult `VillagerEntityMCA` (`mca:male_villager` / `mca:female_villager`, `AgeState.ADULT`), excludes special professions (`outlaw`, `mercenary`, `adventurer`, `cultist`), respects chores/sleep/trade/dialogue/panic/STAY/FOLLOW/peaceful personality, reads MCA guard brain `MemoryModuleType.ATTACK_TARGET` + `GuardEnemiesSensor.isGuardEnemy`, and never installs movement or generic retaliation goals on MCA villagers.
  - Trust & village infrastructure: read-only heart checks (`F` from MCA config, `ceil(F/2)` for magical instruction, `F` for edits and all guard edits, mood ≥ −10), live non-deceased `FamilyTree` immediate-family checks, village building bonuses (Library −20t learn time, Armory adds `clear_shot` to smiths, Infirmary +1 HP practical heal & +10% cleric Blessing threshold for co-residents), and bounded social reciprocity (+2 hearts once per new magical subject under 24,000t pair & 2-global caps; +1 mood once per 24,000t on verified neighbor rescue).
  - Virtual & opt-in loadout traits for `conditions.npc_traits`: `magicnpcs:resident/adult`, `magicnpcs:role/{guard,archer,civilian}`, `magicnpcs:home/{library,infirmary,armory}`, `magicnpcs:trait/{athletic,left_handed,tough}`.
- **Optional Runecraft Ecosystem Companion Bridges.** Isolated, probe-validated bridges with fail-closed safety quarantine:
  - **MCA: Mob Compatibility (0.4.3):** Proxy veto and surrender truce protection (`MobCompatibilityAPI`).
  - **MCA: Crime (1.0.1):** Server-thread custody and restraint suspension for actors, recipients, and initiators (`McaCrimeApi`).
  - **MCA: Kingdoms (0.6.0):** Settlement military-site authority check (`canManageMilitarySites()`) layered with MCA trust for editing guards inside governed settlements (`KingdomsAuthorityApi`).
  - **MCA: Activities (0.1.0+):** Registers `ExternalScheduleProvider` reporting `message.magicnpcs.busy.training` during active instruction or field care (`McaActivitiesApi`).
  - **MCA: Conversations (2.1.0, client-only):** Registers `CinematicGuiExtensionSpi` adding "What could you teach me?" in 1-to-1 dialogue when holding the School Tome, returning a read-only server summary (`TeacherHintPacket`).
- **Six Field Advancements & Conditional Recipe Unlocks.** `magicnpcs:field/{root,supply,learn,teach,rescue,defend}` (`learn` and `defend` wrapped in Forge `ConditionalAdvancement` for `irons_spellbooks`), plus conditional recipe discovery unlocks for both School Tome recipes and `field_wrap`.
- **Unconditional `/magicnpcs training` Command Tree.** `/magicnpcs training inspect <targets>`, `validate`, `stats`, and `unlock <target>` — fully functional even without Iron's Spellbooks.
- **Durable Overworld Persistence (`magicnpcs_field` SavedData, schema 1).** Persists player learned/dormant lessons, Accept Help opt-in, social caps, actor stable sampling seeds, suspended AUTO decisions, equipped lessons, wrap uses, edit locks, and actor mana/cooldown deadlines on the monotonic Overworld game clock, with future-schema read-only safety, corrupt-record quarantine, and batched 64-record compaction every 1,200 ticks.
- **Original 16×16 & 64×64 Artwork and Complete Localization.** Original textures for `school_tome`, `field_wrap`, nine-sliced parchment `panel.png`, all 8 lesson glyphs, and 6 Tome UI icons, plus 100% `en_us.json` coverage for every config key across server, common, and client specs (verified by `LocalizationCoverageTest`).

### Changed

- **Unified 6-Phase Casting Coordinator (`CastCoordinator`) & Reviewed Recipient Policy (`RecipientPolicy`).** All AI, detached script, Easy NPC, and CustomNPCs casts share one validation, lease reservation, focus/range/LOS/corridor clearance, native `TargetEntityCastData` identity verification, and cooldown-before-`Started` commit path. Explicitly classifies all 18 Iron's support spell IDs (`NATIVE_SELF`, `ALLY_ENTITY`, `SELF_OR_EXPLICIT_ALLY`, `ALLY_AREA_FIELD`, `SELF_AREA_FIELD`, `HAZARD_EXCLUDED`).
- **Deterministic Stable Assignment (`StableSampler`, `AssignmentPlan`, `OwnedChanges`).** Replaces `mob.getRandom()` in school generation with a private persisted actor seed; performs transactional preflight-first install/unwind; checks true semantic plan equality so unchanged reloads are genuine no-ops preserving live sessions, goals, mana, and cooldowns; tracks exact owned goal, retaliation (`OwnedSelfDefenseGoal`), attribute base, and path instances.
- **Villager Recruits Refinement.** Live `AbstractRecruitEntity#getOwner()` verification (offline/absent owners denied immediately), passive state 3 restricted strictly to self-rescue only, `allow_training: true` on all four bundled recruit loadouts, and automatic rank-promotion re-evaluation.
- **Configuration & Defaults.**
  - Fresh `config/magicnpcs-common.toml` defaults `compat.mca = true` (preserving existing `false` as a hard opt-out; deprecated server `compat.mca = true` cannot override common `false`), adds `mca.allowUnscopedLoadouts = false`, and adds `[integration]` toggles (`conversations`, `mobCompatibility`, `crime`, `kingdoms`, `activities`).
  - `magicnpcs-server.toml` adds `[field]`, `[mca]`, and `[performance]` (`discoverPerTick`, `aidScansPerTick`).
  - New `magicnpcs-client.toml` adds `[presentation]` (`compact`, `highContrast`, `reducedMotion`, `showHints`, `volume`).
- **Server-Scoped Runtime Indexing (`ServerContext`).** Replaces static pending maps with per-server dimension-indexed loaded mob buckets, coalesced urgent/routine queues, staggered 100-tick UUID-hash discovery, bounded aid scan budgets (16/tick, 65 local candidates, top-16 ranking), and clean world-switch teardown for Easy NPC, CustomNPCs, detached casts, and field services.

### Fixed

- Fixed empty-candidate fallback bypassing hard `disabledEntityTypes` and `[compat]` toggles in `LoadoutManager.resolve` (A01).
- Fixed non-transactional manual school assignment leaving partial NBT/tag mutations on rejected schools (A02).
- Fixed non-deterministic school rerolls on every reconcile (A03) and broad `HurtByTargetGoal` deletion / unconditional navigation stops (A04, A05).
- Fixed hostile targets leaking into self/ally support casts and unverified native raycast bindings (A06), AI vs detached focus/range/clearance parity gaps (A07), foreign `AdditionalCastData` clobbering and inconsistent cooldown-vs-`Started` ordering (A08).
- Fixed Easy NPC / CustomNPCs bridge lifecycle leaks across integrated-world switches and cleared pending reconciliation queues on server stop and level unload (A09).
- Fixed mana/cooldown loss on unload or school swap (A10), delayed career/rank/contextual condition detection (A11), MCA guard brain target blindness (A12), Recruit owner/passive edge cases (A13), client/server Tome interaction races and fake-player exploits (A14), 56 missing config translation keys in `en_us.json` (A15), unverified profile version pins (A16), oversized/unbounded packet/catalog loading (A17), stale tracking of `.pyc` build artifacts (A19), and read-only `getPersistentData()` NBT allocation on untouched entities (A20).

## [0.9.1] — Casting correctness and validation

A correctness patch. Every casting entry point — the AI goal, the detached driver, the CustomNPCs script API and the Easy NPC `magicnpcs:cast` action — now passes the same mandatory validation before anything is written, a spell has one identity rather than one per spelling, a failing spell can no longer leave a caster stuck mid-channel, and a deliberately enormous cooldown can no longer wrap into the shortest one allowed. No new gameplay features, no config migration, no save-data change. This release closes a scoped set of findings from `docs/MAGIC_NPCS_AUDIT_AND_ROADMAP.md`; see **Known limitations** for what it does not close.

### Fixed

- **Enforce NPC-framework eligibility across assignment and casting entry points** (MN-002). The CustomNPCs bridge deliberately refuses to activate against a build it is not pinned to, but through 0.9.0 that pin gated only the *adapter*: adapter resolution fell back to a generic default, so an NPC on an unsupported build still reached the reconciler's assignment path and the manual school writer, and was managed anyway. A new neutral `FrameworkEligibility` gate under `core/caster` is consulted before any write — before a school is saved, before attributes, equipment or goals are touched, before `caster_chance` is rolled, and before a cast is prepared. New reasons: `ReconcileResult.ReasonCode.UNSUPPORTED_NPC_FRAMEWORK` / `NPC_FRAMEWORK_UNAVAILABLE` / `NPC_FRAMEWORK_DISABLED`, `SchoolAssignResult.UNSUPPORTED_NPC_FRAMEWORK` / `NPC_FRAMEWORK_UNAVAILABLE` / `NPC_FRAMEWORK_DISABLED`, and script result code `UNSUPPORTED_NPC_BUILD` (appended last, so existing numeric codes are unchanged). Vanilla mobs, Recruits and Easy NPC are not gated by this; only the exactly-pinned framework is.
- **Apply shared mandatory validation to automatic and external requests** (MN-003). A side-effect-free `CastRequestValidator` now runs framework eligibility, the spell allow-list, the mob-cast manifest, activity permission, target identity/world/liveness/relationship, line of sight, the canonical cooldown and mana — for the AI goal and for every external caller alike. It prepares no spell, creates no managed state, spends nothing, publishes no event and consumes no RNG, so `canCast` and `cast` cannot give different answers. Spell levels are bounded to the spell's own declared minimum and maximum on **both** routes before Iron's reads them for mana, cast time or effect magnitude; the AI's `effectiveLevel` previously returned an authored floor unchecked. An Easy NPC `magicnpcs:cast` action aimed at a target with no valid target is now refused and logged instead of silently becoming a self-cast. Weighted selection, cast chance, wind-up and per-entry conditions remain AI policy and are still bypassed by an explicit scripted cast.
- **Clean up failed cast sessions safely and preserve acceptance accounting** (MN-004). `MobCastSession` now tracks preparation, acceptance, effect entry and termination explicitly. Every Iron's hook is guarded: a spell that throws in `checkPreCastConditions`, `onServerPreCast`, `onServerCastTick`, `onCast`, `onServerCastComplete` or `shouldAIStopCasting` ends that one cast with a single diagnostic naming the spell and stage, and leaves the caster usable — rather than leaving Iron's believing it is still casting, which blocked every later cast on that mob. Cleanup is at-most-once and terminal state is taken **before** the externally re-entrant terminal announcement. Entry into an effect hook is recorded before the hook is called, so an effect that lands and then throws is never refunded and retried. A third-party listener that throws while handling a cast event no longer takes the throw back through the session; the veto path deliberately keeps Forge's own behaviour, so a broken veto cannot be read as consent.
- **Share spell identity, cooldowns and overrides across accepted aliases** (MN-005). `irons_spellbooks:devour`, `minecraft:devour` and a bare `devour` are one spell. Cooldowns are keyed by the canonical registry id, retained keys are compared canonically across a loadout change, and cast events publish the canonical id. A loadout listing the same spell twice under different spellings keeps the first entry in author order and drops the later one with a warning naming both spellings — and a second warning when their cooldown or level overrides disagree, since the first entry's values are what apply. A caster's existing cooldowns are normalised on reconcile, merging equivalent keys onto the **longest** remaining deadline.
- **Handle callback-created detached casts and teardown safely** (MN-013). Completion and cancellation are dispatched synchronously, so a listener may answer one by casting again. `DetachedCastDriver` now stages additions and removals across tick and notification boundaries instead of mutating the list being iterated, refuses to drain recursively, and gives a callback-created session its first advance at the next tick boundary rather than a second advance in the same tick. New detached casts are declined during teardown (`Refusal.SHUTTING_DOWN`), and the guard is scoped to one server lifetime so an integrated client's next world is not left without detached casting. `MagicNpcs.onServerStopped` terminates live sessions **before** clearing the event and managed-state bookkeeping; the previous order cleared the open-cast records first, so every terminal event fired during shutdown was silently dropped.
- **Prevent large cooldown values from wrapping into faster casting** (MN-017). The roadmap's witness: a 30,000,000-tick base at `cooldown_multiplier: 100` is 3×10⁹, the narrowing cast wrapped it negative, and the floor then replaced it with `balance.minCooldownTicks` — a large positive cooldown made the spell cast *more* often. `CooldownResolver` now saturates to `Integer.MAX_VALUE` before narrowing and refuses non-finite or negative multipliers; `ManagedCasterState` holds deadlines as `long` values on the level game-time clock, so the saturation is not merely relocated into the deadline arithmetic. Moving off `mob.tickCount` also fixes a latent bug of its own: that counter restarts at zero when an entity reloads, so a deadline written before an unload read as a very long rest afterwards. Cooldowns remain in memory only, with unchanged unload semantics and no persistence. `cooldown_multiplier` is now validated in the parser (`COOLDOWN_MULTIPLIER_INVALID` error for non-finite or negative, `COOLDOWN_MULTIPLIER_SUSPICIOUS` warning above 1000) — the old `Math.max(0.0, x)` clamp did nothing to `NaN`.
- **Correct segment-to-hitbox clearance calculations** (MN-011). `LineOfFire.distanceToSegmentSqr` projected the protected entity's box *centre* onto the fire line, so a line that passed through the box away from its centre could measure clear. It now computes the exact minimum distance between the segment and the axis-aligned box (zero whenever the segment enters it). Regression: `LineOfFireTest` gains the roadmap's REG-20 certificate (`a = (-5, -4, 0.5)`, `b = (15, 14, 0.5)`, box `[(0,0,0),(10,1,1)]`, radius 1.5, previously reported clear, now blocked) plus reference distances, degenerate segments, box shapes, translation and endpoint-reversal invariance and 200 seeded comparisons against a brute-force oracle.

### Build and testing

- **Correct Iron's compile-artifact provenance while retaining the dependency pin** (MN-001). `irons_spellbooks_compile` claimed `1.20.1-3.16.3`; the pinned CurseForge file id resolves to an artifact whose own `mods.toml` and manifest both say `1.20.1-3.15.0`. The label is corrected, the file id is unchanged, and the separate fact it had been conflated with — the Iron's build the shipped spell manifest's classifications came from — now lives in its own `irons_spellbooks_manifest` property. The jar's `MagicNPCs-Irons-Verified` manifest attribute, which implied a verification no build step performed, is replaced by `MagicNPCs-Irons-Compiled-Against` and `MagicNPCs-Irons-Manifest-Reference`.
- **`checkArtifactProvenance`** (new Gradle task, wired into `check`) compares every declared dependency label against the artifact's own metadata, records SHA-256 for the published artifact and separately for ForgeGradle's remapped derivative, re-checks the CustomNPCs pinned hash, and fails if any optional mod is declared on a configuration that would bundle it. A deliberately wrong label fails it, via `-Pirons_spellbooks_compile=deliberately-wrong`. **`writeBuildBaselineReport`** records checkout, toolchain, resolved compile graph and local JAR hashes.
- **Separate absence smoke checks from required positive integration tests** (MN-015). Through 0.9.0 every integration GameTest opened with "if the host mod is absent, succeed", so a completely green report was indistinguishable from one in which nothing ran. With no profile selected nothing changes and the offline run still proves the soft-dependency path. `-PtestRuntimeProfile=<name>` selects a profile (`irons-floor`, `irons-dev`, `irons-manifest`, `irons-easy`, `irons-customnpcs`, `irons-recruits`, `combined`) that names the mods which must be loaded; a test whose host is missing then fails naming it. The new `checkPositiveGameTestPreflight` task fails before the server boots when a profile's dependencies are not staged, and `verifyPositiveGameTests` rejects a run with zero executed positive tests, any failure, or any skipped positive path. Executed, skipped and failed counts are reported separately.
- **`CustomNpcsCompatGameTests` strengthened.** `spawnNpc` now fails, naming the reason, when CustomNPCs is loaded but its entity type is missing or does not spawn a `Mob`. `anAcceptedCastAnnouncesOneStartAndOneEnding` treats a refused expected-positive cast as a failure under a profile that requires CustomNPCs, and additionally asserts that acceptance spent mana and started a cooldown. `casterGoalSurvivesAiRebuild` now observes an accepted, mana-spending cast before *and* after the AI rebuild, and asserts foreign goals are unchanged — a repaired goal that cannot cast is not a repaired caster.
- **New regression tests.** Unit: `FrameworkEligibilityTest` (REG-06, every gate branch plus vanilla/Recruits/Easy positive controls), `PositiveProfileTest` (REG-35), `CooldownResolverTest` and `CastTimeResolverTest` additions (REG-23: the roadmap witness, integer boundaries, NaN/infinity, negative multipliers, rounding, saturation, and positive controls for the ordinary range), `ManagedCasterStateTest` additions (REG-01/REG-23: long deadlines, alias merge on the longest deadline, canonical retention), `LoadoutParseTest` additions (`cooldown_multiplier` validation). GameTest: `anAliasAndItsCanonicalFormShareOneCooldown` (REG-01), `competingRequestsProduceAtMostOneAcceptedSession` (REG-03), `callbackCreatedCastDoesNotCorruptTheDetachedDriver` (REG-05).

### Known limitations

- **This is a scoped patch, not full roadmap verification.** Several P1 findings are deliberately deferred and remain open. Nothing here should be read as "the integration is verified"; the release closes the findings listed above and no others.
- **Deferred (Phase 2):** stable spell selection across reconciles (MN-006), owned-goal repair (MN-008), foreign retaliation ownership (MN-009), second-world reactivation of the NPC bridges (MN-010), and unchanged-reload behaviour (MN-014). The detached driver's new teardown guard is scoped per server lifetime, which is necessary for that guard alone and is not a fix for MN-010.
- **Deferred (Phase 3, remainder):** support-spell recipient strategy (MN-007) and live collateral/focus checks at effect emission (MN-012). Accepted casts stay bound to the recipient they were authorised for; nothing retargets them.
- **Deferred (Phase 4, beyond these release notes):** the wider documentation closure (MN-016).
- **Deferred (Phase 5):** all enhancements (MN-E01 … MN-E08). The suspected integration issues MN-R01 … MN-R07 remain investigations, not asserted fixes.
- **Fault injection is asserted by construction, not by a running spell.** The exception-safety work (MN-004) is written against every Iron's hook, but the regression suite has no spell that deliberately throws; those paths are covered by review and by the at-most-one-terminal assertions, not by an executed fault.
- **LUMINOUS: BEASTS remains unverified.** It is staged by `-PluminousRuntime` for investigation only; no compatibility is claimed.
- **Launch-time protection is not universal friendly-fire immunity.** Request validation and clearance geometry decide whether a cast may start and where it is aimed. They do not certify what a projectile, chain, field or summon does afterwards — that remains Iron's own ownership rules.
- **Profiles tested by this release.** The unit suite and a clean compile were run. The required-positive GameTest profiles are infrastructure delivered by this release; their runs are recorded separately and are not asserted here.

## [0.9.0] — Native cast-time override and casting-driver observability

Per-spell native Iron's cast-duration control via `cast_time` (absolute ticks) and `cast_time_multiplier` (scaling), with exact backward compatibility when both are omitted. The casting goal heartbeat now lives on managed state and is surfaced in `/magicnpcs why` output, enabling tooling to detect when a mob's AI is not running the vanilla goal selector. Out-of-combat SUPPORT casting gains comprehensive test coverage (no behaviour change). The `-PluminousRuntime` dev profile stages LUMINOUS: BEASTS for integration verification.

### Added

- **Layered spell support and provenance.** Spells now have a five-tier support chain with explicit provenance in diagnostics: (1) `spells.capabilityOverrides` config entries; (2) datapack spell manifests (`data/<namespace>/spell_manifests/<name>.json`); (3) the built-in Iron's table (reviewed against the version this build was tested against); (4) `spells.trustedNamespaces` (treat-as-ADDON_DEFAULT for each spell, with caveats); (5) nothing (UNVERIFIED). `/magicnpcs spells` output now includes a one-letter provenance column `V O M T U` with legend. ADR 0012.
- **Datapack spell manifests.** Pack authors can declare spells' mob-cast capabilities without touching Magic NPCs' config: `data/<any-namespace>/spell_manifests/<name>.json` with format `{"format": 1, "verified_against": "<free text>", "spells": {"ns:path": "CAPABILITY", ...}}`. Capabilities: `DIRECT`, `TARGET_ENTITY`, `TARGET_AREA`, `GROUND_AOE_FORWARD`, `SUMMON`, `ADDON_DEFAULT`, `MULTI_TARGET`, `SPECIAL_PREPARATION`, `PLAYER_ONLY`, `UTILITY_NON_COMBAT`, `UNVERIFIED`. Keys starting with `_` are ignored. Files are merged in resource-id order, and a later file overrides an earlier one with a logged warning (`SpellManifestLoader`). Reloadable on `/reload`, registered before loadout manager so the loadout validation sees new manifests immediately. Problem codes: `MANIFEST_FORMAT`, `MANIFEST_NO_SPELLS`, `MANIFEST_BAD_ID`, `MANIFEST_BAD_CAPABILITY`.
- **`spells.trustedNamespaces` and `spells.capabilityOverrides`.** Two new config settings in `[spells]` block (server config, auto-synced): `trustedNamespaces` (list of namespaces like `traveloptics`, no colon) treats spells from those namespaces as `ADDON_DEFAULT` when no higher layer covers them — a weak claim, not verified, used for single-target add-on spells that work without a manifest. `capabilityOverrides` (list of `ns:path=CAPABILITY` strings like `traveloptics:tidal_lance=TARGET_ENTITY`) outrank manifests and the built-in table, so one spell can be fixed without a datapack. Both config changes apply on reload (trigger the existing `ModConfigEvent.Reloading` handler).
- **Spell-id wildcard filters.** `spells.spellWhitelist` and `spells.spellBlacklist` now accept `namespace:*` wildcard patterns in addition to exact ids (e.g., `traveloptics:*` to block a whole namespace). A non-empty whitelist without wildcards still excludes spells from `spells.trustedNamespaces`; `/magicnpcs validate` prints `Spell support: <N> verified, <N> namespace_trusted, <N> unverified; <N> excluded by spells.spellWhitelist/spellBlacklist` summarizing provenance and filter exclusions.
- **Diagnostic codes and `/magicnpcs why` enhancements.** New codes in `/magicnpcs validate` output: `[NAMESPACE_TRUSTED]` (warning when a spell is claimed by namespace trust only, not verified; friendly-fire uses CORRIDOR shape, no cast-data guarantee; add it to a manifest to silence) for addon spells. `/magicnpcs why` goal table is now sorted by priority then class name (stable under mods that replace goals); header row includes `native-attack` column showing `exact`, `pattern:<regex>`, or `-` for goal matches; after the table, `candidate attack goals not matched: <names>` plus hint to add to `general.suppressibleAttackGoals` or `general.attackGoalNamePatterns`. Info line added for brain AI: `this mob also runs a Brain (<activity>); look/movement may be contested outside the goal selector [BRAIN_AI]`. Mana clamp warning: `max_mana clamped to N (wanted N; attribute range max N) — an attribute range cap applies; see AttributeFix / Apothic Attributes [MANA_CLAMPED]` when Iron's attribute caps conflict with configured mana.
- **`general.attackGoalNamePatterns`.** New config key (default `Attack, Ranged, Shoot, Bow, Crossbow, Gun, Spit, Breath, Charge, Cast`; case-sensitive regexes, matched with `find()` against goal's innermost simple class name only) extends the exact-name list `general.suppressibleAttackGoals` (which also recognizes nested `Outer$Inner` form). Patterns are applied only to goals that are not target goals, not Magic NPCs' own, and declare `MOVE` or `LOOK`, enabling `native_attack: suppress/yield` to work with modded mobs without naming every class. When a goal is matched by pattern, the `/magicnpcs why` native-attack column shows `pattern:<regex>`. Behaviour note: loadouts using `suppress`/`yield` on modded mobs may now suppress/yield to goals that were previously invisible; add a `native_attack: coexist` override per-entity if that is wrong for a specific mob.
- **Per-spell native cast-time override.** Two optional loadout fields control how long an NPC's Iron's spell takes to charge:
  - **`cast_time`** (ticks): absolute override, highest precedence. `"cast_time": 6` makes this spell cast in exactly 6 ticks, ignoring Iron's default.
  - **`cast_time_multiplier`** (number): scales Iron's effective cast time. `0.5` halves it, `2.0` doubles it. Ignored if `cast_time` is set.
  - Both fields are optional; omitting both means exact backward compatibility (Iron's timing is used as-is).
  - Applies to LONG and CONTINUOUS spells only; INSTANT/NONE spells ignore both fields (see `/magicnpcs validate` warning `CAST_TIME_IGNORED` when set on an INSTANT spell).
  - Multiplier applies to Iron's effective cast time (including caster-side modifiers), not the base: a caster with speed boost sees the multiplied value of the boosted time.
  - Parser rejects malformed values (`cast_time` non-integer or negative → `CAST_TIME_NEGATIVE` error; `cast_time_multiplier` non-number or negative → `CAST_TIME_MULTIPLIER_INVALID` error) as file-level errors, not clamped/silenced.
  - When both fields are present, info-level log `CAST_TIME_ABSOLUTE_WINS` ("cast_time overrides cast_time_multiplier for this spell") and the entry keeps both values.
  - For LONG spells the cast duration is time-to-effect release; for CONTINUOUS spells, it is also the channel length. Neither field changes the lifetime of an effect spawned *after* casting completes.
  - Gravity Fissure example (15-tick native cast, 3.16.3): `"cast_time_multiplier": 0.5` resolves to 8 ticks; `"cast_time": 6` resolves to 6 ticks (absolute). The black hole's lifetime comes from spell power, not cast duration.
  - **Before 0.9.0 there was no native cast-duration syntax.** `"windup": 0` only removes Magic NPCs' own pre-cast delay; it cannot shorten Iron's native cast. The two phases are distinct: windup → Iron's cast/channel → effect.
- **Session double-tick guard.** `MobCastSession.tick()` now ignores a second call in the same game tick, guarding against edge cases where both the goal's `start()` and `GoalSelector.tickRunningGoals(true)` advance the session on the same tick. **One-tick consequence:** A `windup: 0` LONG/CONTINUOUS cast previously advanced twice on its start tick and now advances once, so such casts complete one tick later than in 0.8.0. INSTANT casts are unaffected.
- **Casting-driver observability.** `ManagedCasterState` now carries `heartbeat(now)` and `goalHeartbeatAge(now)` fields, stamped by the goal at the top of `canUse()` and `tick()`. `/magicnpcs why` output now includes `casting driver: goal` and `goal heartbeat: N tick(s) ago` (or `never`). When the age exceeds 40 ticks, a blocker is added: `injected casting goal has not been evaluated for N ticks — this mob's AI may not run the vanilla goal selector [GOAL_NOT_EVALUATED]`. This is the signal for a modded mob whose AI bypasses the vanilla goal selector, requiring a fallback cast driver.
- **Validate diagnostic codes:**
  - `CAST_TIME_NEGATIVE` — `cast_time` is less than zero (file-level error, rejects loadout record).
  - `CAST_TIME_MULTIPLIER_INVALID` — `cast_time_multiplier` is not finite or is less than zero (file-level error).
  - `CAST_TIME_ABSOLUTE_WINS` — both `cast_time` and `cast_time_multiplier` are set on the same spell (info, no error).
  - `CAST_TIME_IGNORED` — either field is set on an INSTANT or NONE spell; both are ignored at runtime (warning in `/magicnpcs validate`).
  - `GOAL_NOT_EVALUATED` — goal heartbeat age exceeds 40 ticks in `/magicnpcs why` output.
- **`/magicnpcs why` state section** now prints `casting driver: goal` and `goal heartbeat: N tick(s) ago` (or `never`).
- **`/magicnpcs loadout entity` spell rows** now print `cast_time=<N>t` and/or `cast_time_multiplier=<M>x` when set (omitted when not set, so pre-0.9.0 loadouts read exactly as before).
- **Out-of-combat SUPPORT casting gains regression coverage** (no behaviour change): new unit tests (`SpellEligibilityTest`, `ManagedCasterStateTest`, `CastTimeResolverTest`) and GameTests (`woundedIdleCasterSelfHeals`, `supportOutOfCombatDisabledNeverCasts`, `targetAcquisitionUsesCombatCadence`, `outOfCombatHealSkipsTelegraph`, `outOfCombatHealWaitsForMana`) verify the existing feature's contract. GameTests also verify cast-time override and session guard edge cases (`gravityFissureHalfMultiplierCastsInEightTicks`, `gravityFissureAbsoluteSixWithWindupSix`, `noOverrideKeepsIronsEffectiveDuration`, `scriptedCastIgnoresLoadoutOverride`, `sameTickDoubleTickIsIgnored`). Tests written but not executed in the bare dev environment (full `-PdevRuntime` required).
- **`/magicnpcs audit spells` empirical spell testing.** Two-phase in-game audit (permission level 2; `command/AuditCommand.java`, `integration/irons/SpellAuditRun.java`): RESOLVE mode (default) checks every spell for resolution, provenance, enabled status, cast type, mana cost, effective cast time, and `checkPreCastConditions` calls with each Iron's call guarded. CAST mode (opt-in with literal `cast` keyword; prints a disposable-world warning) additionally runs each spell through a real `MobCastSession` with a 2-tick resolved duration on two spawned no-AI invulnerable zombie dummies, recording mana and nearby-entity deltas and `NO_OBSERVABLE_EFFECT` hint. One run per server, command filters by optional `[namespace]`. Outcomes: OK, PRECAST_REFUSED, DISABLED, EXCEPTION, REFUSED, LIFECYCLE_COMPLETED, CANCELLED, TIMEOUT. Report written to `<gamedir>/magicnpcs/audit-spells-<timestamp>.txt` and `.json` with header (versions, mode, filter), table `id | provenance | cast type | mana | outcome | manaD | entD | detail`, and per-outcome/per-namespace counts. Proves lifecycle, not usefulness; dummies removed on completion, cancel, or server stop. `/magicnpcs audit status` and `/magicnpcs audit cancel` manage the run.
- **`tools/spell_manifest_audit.py` offline heuristic auditor.** Stdlib Python 3 script for modpack authors to draft manifests: `python tools/spell_manifest_audit.py <mods_dir> --out <out_dir> [--irons <jar>] [--namespace ns ...] [--verbose]`. Reads class constant pools (no JVM), finds transitive `AbstractSpell` subclasses, resolves ids from lang keys, infers cast type and heuristic capability with confidence and evidence. Outputs `<ns>.manifest.json` (draft with `_review` list), `<ns>.audit.md`, `summary.md` with calibration against built-in Iron's table (on this machine's instance: 114 Iron's spells, 91.2% exact match). Drafts are heuristic, not runtime-verified; `verified_against` says so. Known limitations: GROUND_AOE_FORWARD is never inferred; re-skinned spells sharing a parent's lang key and multi-id proxy classes (e.g., `ars_n_spells:ars_cross_*`) cannot be resolved.
- **`ADDON_DEFAULT` opportunistic target data.** The new `SpellCapability.ADDON_DEFAULT` enum value marks namespace-trusted spells. Treated as `DIRECT` for friendly-fire geometry (CORRIDOR) and target requirement (not required), but `MobCastSession.begin` (~:183-189) installs target cast data opportunistically when a live target exists, making single-target add-on spells work without a manifest.
- **`-PluminousRuntime` dev profile** (opt-in): loads LUMINOUS: BEASTS V1.2.7 (Forge 1.20.1) at runtime for integration verification. runtimeOnly → never bundled or compiled against. Additive to `-PdevRuntime` (Luminous requires GeckoLib, which `-PdevRuntime` already stages). Luminous Phoenix and Witch Doctor compatibility is **instrumented in 0.9.0 but NOT yet runtime-verified** — the feature is designed but deliberately not implemented until a runtime run shows `[GOAL_NOT_EVALUATED]` on a real mob. Pinned by CurseForge file id (`gradle.properties` lines 46–52).
- **Loadouts for absent mods are skipped, not rejected.** When a loadout's `entity_type` or `profession` namespace is not installed, or when every spell entry belongs to absent mods, the file becomes SKIPPED (status `INAPPLICABLE`) with INFO-level problems only — not an error. This distinguishes "the mod is not installed" from "the author wrote something wrong": `/magicnpcs validate` reports the count and path, the file is invisible at runtime, and upgrades that install the mod automatically enable it. See `core/loadout/RegistryChecks.java` (interface: `modLoaded`), `LoadoutParser` (~:250-256 for entity type, ~:285-289 for profession, ~:327-330 for spell entries), `LoadoutRecord.Status.INAPPLICABLE` (~:50-57), and `LoadoutCatalog.Counts` (~:100-121).
- **Iron's target-raycast facing fix.** Iron's `Utils.preCastTargetHelper` raycasts along the caster's **current facing**, not from pre-installed target cast data. Target spells were therefore refusing a caster that had not turned yet. New `core/caster/CasterFacing.snap(Mob, LivingEntity)` (~:27-42) snaps the caster's yaw/pitch at the target's eyes; `MobCastSession.prepare(caster, target, spell, level)` (~:236-267) calls it before the pre-cast check when a target is required and present. **Behaviour change:** SUPPORT-role target spells (e.g., `blessing_of_life`) now also get the facing snap, previously ATTACK-role only. Record `Prepared(data, ownsCastData, passed, refusal)` (~:220) captures the outcome for testing and auditing.
- **Audit fidelity: new outcomes and refusal classification.** `/magicnpcs audit spells` RESOLVE mode now sets dummy targets and probes via `MobCastSession.prepare`, adding outcomes `EXPECTED_PLAYER_ONLY` (detail "player-only spell; expected for a mob caster") and `PRECAST_REFUSED` with detail "target raycast missed (manifest: TARGET_ENTITY)" for target spells. When a VERIFIED supported capability refuses, `[MANIFEST_SUSPECT]` is appended to the detail. Summary adds `refusals contradicting the manifest: N` (ids listed) and `expected player-only refusals: N`; header prints the manifest reconciliation summary and `WARNING: dummies have no line of sight; target-spell refusals are not meaningful` when applicable. Pure classifier: `core/audit/RefusalClassifier.java` (test `RefusalClassifierTest`).
- **Manifest reconciliation logs stale and unlisted spells.** Removed the manifest rows `soulfire_ray` and `thunder_step`, which have no registered spell in Iron's 3.16.3; the manifest is now reconciled against the live registry at server start (`manifest vs registry` in `/magicnpcs config`). New `core/spell/ManifestReconciliation.diff` compares both directions, excluding the `none` placeholder, and produces summary `manifest: <rows> rows, <n> unregistered, <m> unlisted`. Runs from `integration/irons/ManifestReconciler.runOnce()` on `ServerStartedEvent` (FORGE bus, ~:111-113): WARN per stale row ("remove it or bump VERIFIED_AGAINST"), INFO per unlisted registered spell ("it is unverified until one is added"). See `ManifestReconciliationTest`.
- **GameTest `targetSpellStartsWhenCasterFacesAway`.** Verifies the facing snap: a caster spawned facing away from its target starts a target spell cast (it has 2 ticks to turn; the spawn packet hasn't landed yet). Holder: `IronsCastingTests` (~:1556).
- **Validate command tally fix.** `/magicnpcs validate` tallies now correctly separate fatal errors from warnings. `LoadoutCommand.validateSpells` now returns `{fatal, warning}` counts so the result line matches what was printed. Previously, a non-fatal spell problem (WARN-level) was counted as a fatal error in the output tally, causing `FAILED` when only warnings were present. (`command/LoadoutCommand.java` ~:406-441)
- **Manifest corrections from Iron's 3.16.3 bytecode verification.** Three spells in `SpellManifest.java` have corrected capability mappings with verified rationale (`integration/irons/SpellManifest.java`):
  - **`haste` TARGET_ENTITY → DIRECT:** Raycasts for an ally via `Utils.shouldHealEntity` and falls back to self-casting when no healable entity is hit, so a mob can safely self-cast it as a SUPPORT (self-heal/buff) spell without buffing an unintended target.
  - **`sacrifice` TARGET_ENTITY → SPECIAL_PREPARATION:** Only accepts the caster's own `IMagicSummon` entities as targets, not arbitrary entities.
  - **`wololo` TARGET_ENTITY → UTILITY_NON_COMBAT:** Only accepts a Sheep as its target (recolours wool); never useful for combat.
- **Audit outcome `EXPECTED_UNSUPPORTED`.** A refused spell whose verified manifest capability is not mob-supported (e.g., `SPECIAL_PREPARATION`, `UTILITY_NON_COMBAT`, `MULTI_TARGET`) is now reported as expected with detail "manifest marks this <CAPABILITY>; a mob cannot supply it" instead of `PRECAST_REFUSED` with a false alarm flag. This distinguishes manifest capabilities that legitimately cannot work (`EXPECTED_UNSUPPORTED`) from genuine bugs in the audit probe or manifest (`PRECAST_REFUSED_SUSPECT` when a verified supported capability refuses). Classifier: `core/audit/RefusalClassifier.java` (~:19-64). Summary line added: `expected unsupported refusals: N` (in `integration/irons/SpellAuditRun.java` ~:609-610).

### Changed

- **No functional change to out-of-combat SUPPORT.** ADR 0005 semantics are preserved: ATTACK never eligible without a target; SUPPORT eligible without a target only when hurt or a matching condition has no self-health gate; idle self-heals play no telegraph. Config `balance.supportOutOfCombat` and tick cadence remain as-is.

### Known limitations

- **Luminous compatibility is designed but deferred.** Luminous: Beasts Phoenix and Witch Doctor are instrumented but a shared goal+fallback-driver architecture is deliberately not deployed until a runtime test on the actual mod surfaces `[GOAL_NOT_EVALUATED]`, proving the need.

## [0.8.0] — CustomNPCs, first-class

CustomNPCs is a hand-authored NPC mod: every NPC is placed, dressed, and scripted by a pack author. Unlike Recruits or Easy NPC — where a school caster is opt-in per-NPC through a command or item — authored NPCs should not silently gain spells on install. This release adds CustomNPCs as a first-class integration with respect for authored configuration and explicit opt-in: an NPC needs a datapack loadout, a School Tome assignment, or a match in `[schools.customnpcs]` before it casts.

Magic NPCs now compiles against **CustomNPCs (GBPort Unofficial) 1.20.1.20260711**, the community port. The version is hard-gated: only the exact build listed in `CustomNpcsCompat.SUPPORTED_VERSIONS` is supported; other versions report `PRESENT_UNSUPPORTED` and disable integration entirely rather than silently misbehaving.

### Added

- **CustomNPCs adapter.** Respects authored configuration: faction (never casts at non-hostiles), owner (never casts at the owner), role, job, AI modes (retaliate/moving/navigation), and movement policy (stationary NPCs are pinned, wanderers stay near home, followers hold formation). A caster reads from the NPC's live data every call so changes in the CustomNPCs GUI take effect immediately.
- **AI-rebuild repair.** CustomNPCs clears both goal selectors on a fixed cadence, deleting any goal another mod injected. Magic NPCs queues a reconcile through the existing reconcile system to re-install goals, so a caster never silently stops casting. The repair runs async from the CustomNPCs hook so the dependency graph stays clean.
- **`npc_traits` loadout condition** — gate a loadout on an NPC's authored properties without hard-coding entity types. Trait ids cover role (`customnpcs:role/<name>`), job (`customnpcs:job/<name>`), faction (`customnpcs:faction/<id>`), retaliation AI mode (`customnpcs:retaliate/<mode>`), movement mode (`customnpcs:moving/<mode>`), and navigation type (`customnpcs:navigation/<type>`). Use `all_of` / `any_of` / `none_of` arrays like world conditions; the example loadout in `data/magicnpcs/spellcasters/customnpcs_example.json` ships disabled and ready to copy.
- **Forge-bus events** — two new events on `MinecraftForge.EVENT_BUS`: `MagicNpcCastEvent` (Pre cancelable, Started, Completed, Cancelled with reasons) and `MagicNpcSchoolChangedEvent`. Both carry vanilla types only (no Iron's/CustomNPCs imports needed), so any mod can listen without soft-dep hell.
- **Script bridge.** CustomNPCs scripts see a `MagicNPCs` global with read operations (state queries) and mutations (school assignment/clearing, forcing casts). Cast lifecycle events fire script triggers with positional arguments (signal name, spell, level, etc.); scripts veto a cast in the `cast_pre` event by writing the value `1` to temp data at `magicnpcs.cancel.v1`. A request/response mailbox in stored data lets scripts query and mutate NPC state without a trigger: write to `magicnpcs.request.v1.op` / `.seq` / `.arg.<name>` and read the result from `magicnpcs.result.v1.code` / `.message` / `.value` on the next update tick. Result codes distinguish every failure mode so a script gets a reason, not an exception.
- **`/magicnpcs config` status line** for CustomNPCs showing the bridge status (`absent`, `present_unsupported`, `active_full`, etc.) and the detected version.
- **`-PcustomNpcsRuntime` dev profile** to boot with CustomNPCs alone (lightweight isolation test) and **`-PdevRuntime` now includes CustomNPCs** (full AI-repair and script testing). Both require the fixture jar in `libs/` — see `docs/dev-runtime.md`.
- New config keys with defaults under `[customnpcs]` (server) and `[customnpcs]` (common): repair enable, faction respect, dialog pause, blocked jobs/roles, script trigger id, mailbox/mutations/cancel-handshake switches. Schools under `[schools.customnpcs]` (disabled by default, matching Easy NPC and Recruits precedent).

### Fixed

- **Scripted-cast cooldown parity.** Detached casts (from scripts, dialogs, etc.) now check cooldowns the same way AI-selected casts do, so two paths cannot disagree about how long a spell rests. The gates are identical: mana check, spell allow-list, mob castability, cooldown, and Iron's pre-cast conditions.

### Changed

- **Adapter interface gained four default methods**: `frameworkId()` returns the adapter's namespace (e.g., `customnpcs:npc`), `ownerId()` reads the owner, `traits()` reports mod-specific facts as namespaced ids, and `setHeldItem()` lets a mod place items in inventory. Old adapters keep working; new adapters only implement what they need.
- **New public-API boundary:** the adapter seam no longer knows about school-assignment rules. Each adapter publishes its own `SchoolRollPolicy` so progression mods do not get rolled under each other's configs.

### Migration

- **Nothing breaks for an existing pack.** `[customnpcs].bridgeEnabled` and `[customnpcs].scriptGlobalEnabled` both default on, but `compat.customnpcs` defaults **off** — datapack loadouts targeting `customnpcs:` entity types are inert unless you opt in (same conservative stance as other guard/NPC mods). Authored NPCs do not cast until they are given a loadout or a School Tome assignment.
- The CustomNPCs dependency range is `[1.20.1,1.21)` but the actual support is narrower: only `1.20.1.20260711` activates. Other versions report `PRESENT_UNSUPPORTED` at startup and the bridge does not run. This is deliberate — CustomNPCs is a community port with no API stability promise, and silence at load time would be wrong.

### Known limitations

- **No dynamic trait discovery.** Traits are the NPC's authored properties (role, job, AI modes) as resource ids. Dynamically creating a CustomNPC with a job that is not in `CustomNpcsIds` will log a warning but the id will still be available in a condition (`customnpcs:job/unknown_123`). Updating to a CustomNPCs build with a new job means updating Magic NPCs to know its name.
- **Recipes and creative tabs are not wired.** The School Tome can be obtained for CustomNPCs but has no UI integration with the CustomNPCs recipe editor. Future work.

## [0.7.0] — Easy NPC, properly

Easy NPC "support" in 0.6.x was a name in a config array. `[compat].easynpc` existed, the loadout
guide carried an example flagged *"verify; Easy NPC ids vary by variant"*, and there was no compile
dependency, no adapter, and no test — an Easy NPC with a loadout cast like any anonymous mob, with no
idea who owned it or what faction it was in. This release makes it a first-class integration on the
same footing as Villager Recruits.

Magic NPCs now compiles against **Easy NPC: Core 7.11.0** (MC 1.20.1 Forge) as a soft dependency, and
everything below is inert unless that mod is installed. See
[ADR 0010](docs/decisions/0010-easy-npc-integration.md) for the design and the rejected alternatives.

### Added

- **Easy NPC adapter.** Owner and faction awareness (an Easy NPC never casts an attack spell at its
  owner, at a sibling NPC with the same owner, or at anything sharing its faction), mana scaled by the
  NPC's Easy NPC experience level, casting suppressed while the NPC is paused, and movement that
  honours an immovable flag or a home position.
- **`magicnpcs:cast` action.** An Easy NPC action of type `CUSTOM` reading
  `magicnpcs:cast <spell_id> [level] [self|target]`, so a dialog button or a trigger can make an NPC
  cast. Applies the same spell allow-list, mob-castability and mana rules as an ordinary cast.
- **Dialog conditions** `magicnpcs:has_school`, `magicnpcs:can_cast` and `magicnpcs:has_mana`, so a
  dialog option can be offered only when the NPC can actually honour it.
- **`magicnpcs:cast_spell` objective**, registered with Easy NPC's objective registry. Easy NPC has no
  UI for custom objectives, so it is applied by preset or command; a loadout or a School Tome
  assignment does the same thing more easily.
- **`[easynpc]` config section** — `enabled` (default **false**), `manaPerLevel`, `useObjective`,
  `respectFactions` — and **`[schools.easynpc]`** — `enabled` (default **false**), `casterChance`,
  `assignmentMode`, `typeSchools`, `minLevelToCast`.
- **`/magicnpcs why` reports Easy NPC state**: pause, owner, faction, experience level, navigation,
  and whether the casting objective is present and registered. The startup line now names the detected
  Easy NPC core and configuration-UI versions.
- Verified Easy NPC entity ids in [`docs/loadouts/`](docs/loadouts/README.md), replacing the
  unverified example.

### Fixed

- **A second progression mod was silently governed by the first one's config.** The school-assignment
  branch was gated on the adapter's `schoolAssignable` alone and then read `[schools.recruits]`
  directly, so any adapter answering that true was rolled under Villager Recruits' caster chance, rank
  threshold and type map while its own section did nothing. Each adapter now publishes its own
  `schoolRollPolicy`. No behaviour change for a Recruits-only install.

### Changed

- `"native_attack": "suppress"` and `"yield"` now recognise Easy NPC's attack goals
  (`BowAttackGoal`, `CrossbowAttackGoal`, `GunAttackGoal`, `CustomMeleeAttackGoal`), so a "pure caster"
  conversion works on an Easy NPC. Matching is by simple class name, as before.
- Casts that no goal owns are driven to completion by a new server-tick driver. Without it a scripted
  cast would charge its mana, start Iron's channel and hang, leaving the mob unable to cast again.

### Migration

- **Nothing changes for an existing pack.** `[easynpc].enabled` and `[schools.easynpc].enabled` both
  default to off, and no Easy NPC loadouts ship in the jar.
- Enabling Easy NPC casting needs **two** switches: `compat.easynpc` (admits loadouts on the
  `easy_npc:` namespace) and `easynpc.enabled` (the adapter). This is deliberate — the first is about
  which datapacks apply, the second about whether the mod's NPCs cast at all.
- The Easy NPC dependency range is `[7.11,8.0)`. Easy NPC states its API may break in minor versions,
  so the range says what has actually been checked rather than admitting everything below 8.0.
- **The deprecated server-side `[compat]` block is *not* removed in this release**, despite 0.6.x
  documenting 0.7.0 as its removal point. It is now scheduled for 0.8.0. This release is an
  integration, and pairing it with a config migration would mean anyone who had not yet moved their
  toggles silently lost them at the same moment their NPC behaviour changed — two unrelated causes for
  one symptom. Both file locations are still read; a toggle is on if either enables it.

### Known limitations

- **Per-NPC configuration is still commands and datapacks.** Easy NPC's configuration UI cannot be
  extended by another mod — `ConfigurationType` is a closed enum with no registration hook — so a
  Magic NPCs tab is not possible. A standalone screen opened from the School Tome is planned for 0.8.0.
- **Preset portability is untested.** Easy NPC presets serialize the whole entity, so a caster's stored
  school *should* travel with its preset, but that round trip has not been verified and is not claimed.

## [0.6.3] — casters that know where to stand

Follow-up to 0.6.2. Villager Recruits have cast spells since 0.4.0 and still do; what they could not
do was *behave* like casters. Decompiling the Recruits jar makes the reason concrete:
`AbstractRecruitEntity.registerGoals()` gives **every** recruit a `RecruitMeleeAttackGoal`, and only
the ranged types get a ranged goal on top. A plain `recruits:recruit` handed a magic-missile loadout
has a melee goal, no ranged goal, and a `getMeleeStartRange()` of 32 — so it closes to sword range and
casts on the way in. It is infantry that occasionally throws a spell. (A captain is not in that group:
`CaptainEntity` extends `BowmanEntity`, so it already has ranged AI and a melee-start range of 5.)

### Added

- **Casters reposition.** A mob whose own attack AI is suppressed now backs off when a target is
  inside its minimum range and closes when the target is beyond its maximum, holding the band where
  its own spells are eligible. The band comes from the loadout's own `min_range`/`max_range`, so
  there is one place a pack states where a mob fights and no way for two settings to disagree.
- **It obeys the orders its owner gave it.** Movement goes through a new `movementPolicy` on the
  adapter seam, so a mod's command system decides how much latitude the NPC has. The Recruits adapter
  maps that onto `getShouldHoldPos` / `getShouldFollow` / `getShouldMovePos` and the formation flags:
  a recruit holding a position gets a short leash, one following its owner a longer one, and one in a
  formation or marching to a position is pinned and does not move at all. Policies compose the same
  way every other adapter rule does — the most restrictive answer wins, so registering an adapter can
  only ever make an NPC less free.
- **A caster holds still while channelling.** The cast session re-aims every tick; walking at the
  same time throws that aim away, and a channelled spell that reads the caster's look angle would
  spray.
- **Rank raises spell level.** A progression NPC's rank (a Recruit's XP level) previously scaled only
  its mana pool. The loadout's `level` is now a floor that rank raises toward the spell's maximum,
  bounded by `balance.rankLevelMaxBonus`. Every read of a spell's level — the telegraph, the
  affordability check, the cast, the diagnostic table — goes through one resolver, because checking
  affordability at one level and casting at another makes the caster silently never cast.
- `general.suppressibleAttackGoals` gains the four Recruits attack goals by default, so
  `"native_attack": "suppress"` works on a recruit without having to discover that list first.
  Suppression has been reversible since 0.6.2, so listing them costs nothing when unused.
- `/magicnpcs why` reports the movement policy and its reason code, and shows `lvl1->3` in the
  per-spell table when rank has raised a level.

### Changed

- **Nothing, for existing worlds.** The movement goal engages only where a loadout already sets
  `"native_attack": "suppress"`, and the shipped recruit loadouts keep the default `coexist` — they
  remain battlemages that fight with their weapon and cast alongside it. `native_attack: "suppress"`
  is now documented as the one-line way to build a pure caster.

### Removed

- `recruits.useIronsAI`, `recruits.ironsAiSpeed` and `recruits.ironsAiIntervalTicks`. The first has
  had no effect since 0.6.2; the other two had **no readers at all** and did nothing in any version
  that shipped them. Delete them from `magicnpcs-server.toml` or let Forge drop them.
- The last traces of the Iron's-AI path: the startup warning, the `/magicnpcs config` row, its
  GameTest, three lang keys, and an empty `mixin/` package left behind by the 0.6.2 deletions.

### Why not Iron's own `WizardAttackGoal`

It was considered and rejected on three counts, each from the Iron's 1.20.1-3.16.3 bytecode:

1. Its constructor does `this.mob = (PathfinderMob) spellCastingMob` — a hard cast, so the
   `IMagicEntity` must *be* the mob and a Mixin is mandatory.
2. It declares `MOVE`, `LOOK` and `TARGET`, and knows nothing about hold-position or formations — it
   would override the player's orders, and claiming those flags reintroduces the goal-starvation bug
   ADR 0002 exists to prevent.
3. Its API is four spell lists and a quality float. `min_range`, `max_range`, `safety_radius`,
   `cast_chance`, `cooldown`, `weight` and `condition` cannot be expressed through it, so the loadout
   contract would be lost by construction — which was the original defect.

Recruits' own `RecruitRangedBowAttackGoal` was the model instead: it repositions while consulting the
command system, and declares `LOOK` rather than `MOVE` — flags govern goal scheduling, not access to
the navigation API. See
[ADR 0009](docs/decisions/0009-caster-movement-and-rank-scaling.md).

## [0.6.2] — the datapack that was listed, validated clean, and did nothing

A player added a spellcaster datapack, ran `/reload`, saw it listed, ran `/magicnpcs validate` and was
told there were no issues — and their skeletons still did not cast. Most of the other commands copied
from the project page produced red syntax errors. That report was reproducible and was not one mistake;
it was the intersection of several defects, and a full audit of the 0.6.1 build turned up more of the
same class. This release addresses that audit.

### The reported failure

- **`/reload` could not turn an existing mob into a caster.** The reload handler walked loaded entities
  with `if (!hasSpellGoal(mob)) continue;` — a precondition that skips exactly the mobs a newly added
  datapack is meant to reach. A skeleton that existed *before* the datapack was added had no Magic NPCs
  goal, so every reload passed straight over it and the only way to get a caster was to spawn a fresh
  one. A reload now reconciles **every** loaded mob, in bounded batches across server ticks, and reports
  how many casters it installed, removed, or failed to reconcile.
- **`/magicnpcs validate` could not see the file most likely to be broken.** It read the map of
  successfully parsed, post-override loadouts. A file that failed to parse had already been logged and
  discarded; a file in the wrong folder was never discovered at all. Bundled optional loadouts kept that
  map non-empty, so "no issues found" was a true statement about a set the user's file had never
  entered. Validation now reports **every discovered file** with its status — active, shadowed,
  suppressed or rejected — the exact JSON pointer of each problem, and a suggestion where one can be
  inferred. It also states plainly what it cannot see: a file outside `data/<namespace>/spellcasters/`
  never reaches the mod at all, and validation says so instead of implying the pack is fine.
- **Most advertised commands were not commands.** `/magicnpcs loadout` and `/magicnpcs school` are
  headings that need a subcommand, and `/magicnpcs config` was advertised but not registered in the
  0.6.1 binary at all — which is exactly why `/magicnpcs validate`, the one complete line on the page,
  was the one that worked. Every intermediate node now prints its executable forms with copy-paste
  selector examples, `/magicnpcs config` is back, and the command index lists only complete commands.

### Spell execution

- **Iron's cast lifecycle is now actually run (`MobCastSession`).** The old bridge checked pre-cast
  conditions, called `onCast` directly, and deducted mana. It never called `MagicData.initiateCast`,
  `onServerPreCast` or `onServerCastTick`, and had no notion of a continuous cast — so every spell whose
  effect lives in a cast tick did nothing visible while still charging mana and starting a cooldown:
  starfall's comets, blaze storm's fireballs, ray of siphoning's channel, telekinesis' pull. Casting now
  follows the same order Iron's own casting mobs use, including cancellation, so an interrupted channel
  tears down what its pre-cast created instead of leaking it.
- **Mana and cooldown have one documented transaction point.** Both are charged once, when Iron's
  accepts the cast — the same point a player pays. A spell that is refused before then costs nothing.
- **Spell support is a reviewed manifest, not a guess.** 0.6.1 mapped four spell paths explicitly and
  defaulted *everything else* to "aimed projectile, supported", so the validator and the runtime both
  claimed support for essentially the whole Iron's registry, player-only spells included. Every
  `AbstractSpell` in the Iron's 1.20.1-3.16.3 jar was disassembled and classified on what it actually
  does; the result ships as `SpellManifest`. Anything outside it — an add-on spell, or a newer Iron's
  than this build was checked against — is **UNVERIFIED** and is not cast unless you opt in with
  `spells.allowUnverifiedSpells`. `/magicnpcs spells` and `/magicnpcs validate` now distinguish
  *supported*, *unsupported* and *unverified*, which are three different answers.
- **The declared Iron's range now matches what was tested.** `mods.toml` accepted everything below
  4.0.0; it now ends at 3.17.0, where the verification ends.

### State safety

- **A reload no longer heals your casters.** `applyLoadout` called `initMana` every time and kept
  cooldowns as fields on the goal it was about to replace, so editing a datapack mid-fight refilled
  every caster's mana, cleared every cooldown and reset the decision cadence. Cooldowns, the decision
  deadline and the mana-initialised flag now live in per-entity managed state; mana is filled once, on
  first activation, and a reload that changes nothing does nothing.
- **`native_attack: "suppress"` is reversible.** It used to remove the mob's own attack goals outright,
  with nothing recording how to rebuild them — so a mob that had ever been a suppressing caster could
  never swing its sword again, whatever you changed afterwards. Suppression is now a lease: the original
  goal object is wrapped, held inert at its own priority, and handed back intact when the lease ends.
- **The master switch takes effect immediately.** `general.enableSpellcasting` was read when injecting a
  goal and in the mana tick, but an already-installed goal never consulted it again. It is now checked
  on every decision, *and* a config reload reconciles the world.
- **Equipment tracks the loadout it was granted for.** The permanent "already equipped" latch meant a
  changed loadout could never grant its new gear. The mark is now the loadout's identity, so a genuine
  change applies once — and only once.
- **Reload counts are truthful.** `tryInject` returned `true` even when application had bailed out for a
  mob with no mana attributes, so a reload could report rebuilding casters it had not built. Every
  reconcile returns a typed outcome and reason code, and the counts come from those.

### Restored from 0.6.0

These were present in the 0.6.0 binary, absent from 0.6.1, still advertised, and never announced as
removals.

- **`/magicnpcs config`**, extended with the catalog generation, reconciliation state, the built-in
  loadout toggles, and the manifest's coverage. It also prints the real config paths: Forge's server
  config is per-world under `<world>/serverconfig/`, not `config/`.
- **`caster_chance`** on a loadout — the probability an individual NPC is a caster at all. Rolled once
  per NPC and persisted, so a reload can never flip an NPC into or out of being a caster.
- **`require_held_item` / `required_items` / `required_hand`** per spell, so one spell can need a staff
  while others do not. Separate from the global `equipment.requireSpellFocus`, which gates all casting.
- **`[builtinLoadouts]`** — per-loadout switches for the loadouts Magic NPCs itself ships, so you can
  keep an NPC mod and drop our spells for it without writing a datapack.
- **Raid ally protection.** A raider will not catch another raider from the same raid in its line of
  fire (`targeting.protectRaidAllies`).
- **The sitting-companion gate.** A tamed companion ordered to sit does not cast. It is now its own
  policy rather than a branch inside owner protection, so switching owner protection off no longer
  switches it off too (`targeting.sittingPetsMayCast` opts back in).

### Adapters, schools and safety

- **Adapters compose instead of competing.** The single highest-priority applicable adapter used to win
  and the rest were discarded — so a recruit that was also a pet, or on a team, or in a raid, lost that
  protection *because* a more specific adapter existed. State blockers now combine with AND, ally
  relationships take the most protective answer, and only mana/rank scaling comes from one selected
  provider.
- **A manual school assignment no longer silently falls back to a datapack.** If a hand-assigned school
  yields nothing today — schools disabled, the school gone from Iron's, the pool emptied by a config cap
  — 0.6.1 quietly installed the datapack loadout instead, contradicting the command's own promise that a
  manual assignment overrides any loadout. The three states are now explicit (`AUTO`, `MANUAL_SCHOOL`,
  `MANUAL_DISABLED`) and a manual school installs that school or nothing, with the reason visible.
- **`/magicnpcs school auto <targets>`** returns an NPC to automatic assignment. There was previously no
  way to undo a manual assignment at all.
- **School pools classify by targeting, not by name.** A spell that needs a hostile target can never be
  a self-cast, whatever it is called; the name-keyword heuristic is now the last resort rather than the
  whole rule.
- **Friendly-fire geometry follows the spell.** Everything was measured against a straight caster→target
  corridor. A forward ground AoE lands in front of the *caster* and a target-area spell detonates around
  the *target*; both are now measured where they actually go, and `/magicnpcs why` names the shape and
  the entity that blocked the shot.

### Loadout schema

- **Unknown keys are reported.** `max_manna`, `spell_id` or `castchange` used to be read by nobody and
  mentioned to nobody. They are now a warning by default (an error under `general.strictLoadoutSchema`)
  with the key that was probably meant.
- **A restriction that empties itself is an error.** Invalid values in `dimensions`, `difficulties`,
  `biomes`, `moon_phases` or `required_items` were dropped silently, and an empty restriction list means
  "allow anywhere" — so a typo *widened* the condition instead of narrowing it.
- **Cross-field checks**: inverted `min_range`/`max_range` and `min_y`/`max_y`, moon phases outside 0–7,
  fractions outside 0–1 (with a hint when the value looks like a percentage), and cooldowns large enough
  to be seconds someone forgot to convert.
- **Registry checks**: `entity_type`, `profession` and item ids are resolved, so an unregistered id is
  named instead of producing a loadout nothing can ever match.
- **The bare `{ "enabled": false }` stub works again.** The documented way to switch off a shipped
  loadout is a stub at the same data path; 0.6.1's parser demanded `entity_type` before it read
  `enabled` and rejected exactly that file. The key is now inherited from the loadout being shadowed,
  and the inference is recorded so you can see it happened.

### Recruits

- **`recruits.useIronsAI` is disabled and warns if set.** It handed Iron's `WizardAttackGoal` a bare
  list of spells and discarded every per-entry setting in the loadout — level, weight, ranges, safety
  radius, cast chance, cooldown, wind-up, reactive conditions — while the mixin behind it reported
  `isCasting() == false` and no-oped the lifecycle methods that goal depends on. One config toggle
  therefore changed what a datapack *meant*. The path and its mixin are removed rather than left as a
  trap; recruits use the built-in casting goal, which honours the whole loadout.

### Diagnostics

- `/magicnpcs loadout entity` shows **desired vs installed**: what the mob would resolve to now, what
  its goal is actually running, and `STALE` when those differ.
- `/magicnpcs why` reports the last reconcile and its reason code, catalog staleness, the live cast
  session, the composed adapter list, and stable bracketed codes (`[COOLDOWN]`, `[NO_TARGET]`,
  `[FRIENDLY_FIRE]`, …) so support and tests can refer to a blocker without matching prose.
- `/magicnpcs validate resource <id>` and `/magicnpcs validate id <entity_type>` focus on one file or
  one entity type.
- `/magicnpcs reconcile [targets]` re-evaluates managed state on demand.
- Startup logs the mod version, git commit, build time and detected dependency versions; the jar
  manifest carries the same.

### Tests

- Required GameTests for the audit's acceptance criteria: an already-loaded mob becomes a caster on
  reconciliation, a reload preserves mana and cooldowns, the master switch blocks an installed goal,
  `native_attack` suppression is reversible, a sitting pet does not cast, and an unsupported spell
  spends nothing.
- Unit coverage for the schema contract, resource statuses, restriction-widening, the `enabled:false`
  stub, content hashing, and adapter composition. 112 unit tests, up from 77.
- `./gradlew check` fails when `gradle.properties`, the changelog heading and `mods.toml` disagree on
  the version.

### Known limitations

- Spells needing Iron's mob-specific preparation (`teleport`, `frost_step`, `blood_step`,
  `burning_dash`, `ray_of_siphoning`) are marked unsupported rather than half-implemented: Iron's
  prepares them through `IMagicEntity` hooks a foreign mob cannot provide.
- Loadout context `conditions` remain a **snapshot**, evaluated when a mob is reconciled rather than
  continuously. Crossing a biome boundary does not re-pick a loadout until the next reconcile; the docs
  now say so rather than implying otherwise.

## [0.6.1] — the School Tome actually works, and villagers actually cast

A player asked how to make a villager a spellcaster, then reported that the School Tome did nothing on
their recruit, that there was no way to craft it, and no way to tell which NPC had which school.
Chasing those three turned up a cluster of features that did not work at all. Every root cause below
was confirmed against the Forge 47.4.16 patch set and the Recruits 1.15.2 / Iron's 3.15.2 jars.

### Fixed

- **The School Tome was unreachable on villagers and recruits — its two documented targets.** Forge's
  `Player#interactOn` calls `entity.interact(...)` *before* an item's `interactLivingEntity`, and
  returns early if it consumed the click. Recruits returns SUCCESS for its owner both when sneaking
  (opens the recruit's inventory — exactly what was reported) and when not (cycles follow state), and a
  vanilla villager opens its trade screen. The Tome's logic now runs from a
  `PlayerInteractEvent.EntityInteract` handler, which fires before either.
- **~20 Iron's spells did nothing when NPC-cast, while still charging mana and setting a cooldown.**
  `checkPreCastConditions` is where many Iron's spells *build* their cast data — `HasteSpell` raycasts
  for a target there, spawns a `TargetedAreaEntity` and installs a `TargetedTargetAreaCastData`, and
  `onCast` skips its whole effect without it — but the bridge only called it for the four target-locked
  spells. Every spell now gets its pre-cast step, and a `false` return skips the cast instead of
  spending mana on nothing. Affected `haste`, `blessing_of_life`, `healing_circle`, `sunbeam`,
  `chain_lightning`, `slow`, `wololo`, `arrow_volley`, `blight`, `earthquake` and more — two of which
  ship in the default `schools.supportSpellIds`.
- **Friendly-fire protection was inert at its default radius.** The line-of-fire scan compared ally
  *feet* positions against a segment drawn between two *eye* positions, so an ally standing squarely in
  the line measured ~1.6 blocks away — outside the default `safety_radius` of 1.5. It now measures
  against the whole body, so `friendlyFireCheck`, `protectBystanders`, `protectOwners` and the Recruits
  ally logic do what they say. Spectator and creative players no longer block a cast.
- **A villager with an unmapped profession was permanently barred from ever casting.** The spawn roll
  sticky-marked it a non-caster whenever no school mapped to its profession — 8 of the 15 vanilla
  professions by default — so adding that profession to `professionSchools` later could not rescue any
  existing villager. Only a *decided* outcome (a lost caster-chance roll) is sticky now. The same
  applied to a pool emptied by `maxRarity` / `maxSpellLevel` / `allowedCastTypes` / the spell
  allow-deny list, which are config states, not verdicts.
- **A manually set school reverted on the next chunk reload, and "clear" did not stick.** Goals are not
  persisted, so re-injection resolved the explicit loadout first and threw the player's choice away —
  which is why the Tome and `/magicnpcs school` appeared to do nothing lasting on recruits. A school
  set by hand is now a per-NPC override that outranks any loadout and survives reloads.
- **`/reload` never rebuilt casters already in the world.** The goal captured its loadout by reference,
  so an author's edit only applied to mobs that joined afterwards — despite the docs telling them to
  `/reload`. Live casters are now rebuilt on datapack sync.
- **A datapack weight could crash the server.** Weighted spell/loadout/equipment picks summed weights
  into an `int`; a large weight, or a moderate one scaled by `matchedConditionWeightBonus` (up to
  100×), wrapped negative and made `RandomSource.nextInt` throw out of `Goal#canUse()` into the level
  tick. Totals now saturate instead of wrapping.
- **Removing a casting goal could deadlock a mob's AI.** `applySchool` / `clearSchool` used
  `GoalSelector#removeAllGoals`, which never calls `stop()`, so a running goal kept its MOVE/LOOK/TARGET
  locks forever and left its telegraph glow behind. Both now use `removeGoal`.
- **A caster that idled just before a fight could not act for up to 5 seconds** (2 minutes at the config
  maximum): the out-of-combat cadence was committed before a target appeared and could only ever move
  later. Acquiring a target now pulls the next decision back to the combat cadence.
- **`recruits.enabled = false` removed friendly-fire protection but left casting on**, so recruits
  would blast their own owner. The toggle now suppresses recruit *casting* and rank scaling; the
  diplomacy and ally logic is never removed.
- **A recruit ordered Passive could not heal itself**, which is when it needs to most. The command
  state now gates attacking, not self-cast support.
- **A telegraph glow could be permanent.** `setGlowingTag` writes saved NBT, but only the goal's
  `stop()` cleared it — so a mob that unloaded, died, or was on a server stopped mid-wind-up came back
  outlined forever. Ownership is now recorded in NBT and stranded glows are cleared on join.
- **The Tome's cycle could trap itself on an empty school forever**, because a failed assignment leaves
  the stored school unchanged and the next click recomputed the same one.
- **A blacklisted spell written as a bare id** passed the goal's filter but was refused at cast time,
  and since a refused cast sets no cooldown the mob replayed its wind-up indefinitely. Filtering now
  happens on the resolved id.
- **`windup: 1` behaved as `0`**, and every LONG channel finished a tick early: a goal started during a
  `GoalSelector` tick is also ticked during it, so a configured N produced N-1 ticks.
- **`SpellcasterIllager$SpellcasterCastingSpellGoal`** — shipped in the default suppressible-goal list —
  could never match, because `getSimpleName()` returns only the inner name for a *named* nested class.
  So `native_attack: "suppress"` never removed an evoker's casting goal.
- Current mana is clamped when max mana is rescaled down (Iron's only clamps for players), so lowering
  `manaMultiplier` or dropping difficulty no longer strands a mob above its new maximum.
- The selection scan is no longer re-run every other tick when every spell is blocked.
- `/magicnpcs school info` reports which source is actually driving the mob, not just the stored
  school — the two could disagree.
- `/magicnpcs spells` is op-gated, matching the README's "all op-only"; `school info` reports "no mobs
  selected" like its siblings; `SchoolReroll` failure lists keep the documented order-tried;
  `/magicnpcs spells` no longer NPEs on an addon spell with no registry id.
- Reading school data no longer forces an empty `ForgeData` compound onto every mob in the world (the
  other half of backlog B1).

### Added

- **A craftable School Tome.** It had no recipe and no loot source at all. Two recipes ship under
  mutually exclusive conditions, so exactly one always loads: arcane essence + blank runes when Iron's
  Spellbooks is installed, amethyst + lapis when it is not.
- **Right-click an NPC with the Tome to inspect it** — the only way a survival player can see an NPC's
  school, since `/magicnpcs school info` needs op and the school particles only show during a wind-up.
  It reports which source is actually driving the mob. Sneak-right-click cycles; cycling past the last
  school clears, so "stop casting" stays reachable from the item.
- **`schools.villagers.selfDefense`** (default **off**) — lets a school villager retaliate when
  attacked, so its ATTACK spells are reachable at all.
- Defensive self-buffs added to the default `schools.supportSpellIds` (`oakskin`, `evasion`,
  `invisibility`, `spider_aspect`, `ice_block`, `frost_step`, `shield`, `fang_ward`, and the missing
  healing spells), and a villager is no longer given a school that yields no support spell. Under the
  stock lists four of the six mapped professions — farmer, weaponsmith, toolsmith, fletcher — landed on
  an attack-only school, producing a caster that regenerated mana forever and could never cast.

### Changed

- **Docs: villagers do not cast during raids.** Seven places claimed raids give a villager a target.
  They do not — a vanilla villager has an empty `GoalSelector` and nothing ever calls `setTarget` on
  it; raid behaviour for villagers is hiding. Offensive villager casting needs a guard/NPC mod or the
  new `selfDefense` toggle.
- **Docs: three config keys that do not exist.** `schools.command.permissionLevel`, `schools.item` and
  `schools.command.enabled` were documented; the real paths are `schools.control.commandPermissionLevel`,
  `schools.control.itemEnabled` and `schools.control.commandEnabled`.
- `irons_spellbooks:cure_wounds` dropped from the default support list — no such spell exists in Iron's.
- The telegraph sound is categorised by what the caster is, so a player-owned recruit's tell no longer
  plays under "Hostile Creatures".
- `mods.toml` no longer describes the mod as "tag-driven"; it is datapack-driven.

### Migration

- `windup` values now mean what they say. Existing packs get one extra tick of wind-up per attack
  spell — imperceptible, but re-tune if you had compensated for the old off-by-one.
- If you relied on `recruits.enabled = false` to stop the Recruits adapter while keeping recruits
  casting, they now do not cast at all. That combination previously ran them with no owner protection.
- Spells that were silently doing nothing now either work or are skipped without spending mana, so
  loadouts using them will visibly change behaviour.

## [0.6.0] — casting reaches the mobs it should, and the mod explains itself

The release that answers "X isn't happening and I can't tell why". Mobs with their own ranged AI
(the vanilla witch, and modded equivalents) now cast at all; skeletons shoot **and** cast instead of
casting instead of shooting; support NPCs heal without waiting to be attacked; a datapack loadout
beats the mod's own without needing a flag; magic-school rerolls say what they tried and why; and
`/magicnpcs why` answers the question directly for any live mob. Every root cause was confirmed
against 1.20.1 / Iron's 3.15.2 bytecode before a line was written — see
[`docs/findings/0.6.0-investigation.md`](docs/findings/0.6.0-investigation.md).

**Read the Migration section.** Cooldowns now count real game ticks, which makes existing packs'
casters roughly twice as fast until re-tuned.

### Added
- **`/magicnpcs why <targets>`** — for a live mob, in the order the casting goal itself checks and
  stopping at the first blocker: whether a casting goal was injected (and if not, why not); the full
  goal environment as `priority | class | flags | running`, with any goal that starves the casting
  goal named explicitly; the state gates; target, distance and line of sight; mana and regen; and a
  per-spell table giving cooldown remaining, mana cost, range, condition, and *which entity* is
  blocking a friendly-fire check. Op-only and genuinely read-only.
- **`/magicnpcs school pool [school]`** — per-school survivor counts and, for a named school, the
  exact filter that dropped each spell (`maxRarity`, `maxSpellLevel`, `allowedCastTypes`, the
  blacklist, or Iron's own per-spell config). The direct answer to "is there something I'm missing in
  the configs?"
- **Reload summary in the log** — one line per allowed school (`fire: 7 of 19 spells castable`), a
  warning for any school that can never be assigned, a warning when a compat toggle is off while the
  owning mod *is* installed, and a line naming which loadout won an override contest and which pack it
  came from.
- **Out-of-combat support casting** — a wounded caster with no hostile target now uses its SUPPORT
  spells. Self-cast only, on the separate `balance.supportOutOfCombatIntervalTicks` cadence
  (default 100 ticks), and only while below `balance.supportHealthThreshold`. ATTACK spells are never
  selected without a target. Turn the whole thing off with `balance.supportOutOfCombat = false`.
- **`"enabled": false` on a loadout** — the datapack off switch. A disabled loadout removes itself;
  combined with `"replace": true` it suppresses every loadout for that `entity_type` + `profession`,
  so one small JSON file stops a mob type casting with no jar edits. A disabled loadout may omit
  `spells` entirely.
- **`general.disabledEntityTypes`** — the same escape hatch with no datapack at all: list entity type
  ids that must never cast.
- **`"native_attack"` on a loadout** — how the casting goal coexists with the mob's own attack AI:
  `"coexist"` (default), `"suppress"` (remove the mob's native attack goals — a "pure caster"
  conversion, and every removal is logged), or `"yield"` (only cast while no native attack goal is
  running).
- **`"goal_priority"` on a loadout** and **`general.castingGoalPriority`** — tune the `GoalSelector`
  priority the casting goal is injected at, per entity type or globally.
- **`schools.allowedCastTypes`** (default `["INSTANT", "LONG"]`) — which Iron's cast types a generated
  school pool may draw from.
- **A tested `minecraft:witch` example loadout** at
  [`docs/loadouts/examples/witch.json`](docs/loadouts/examples/witch.json).
- **`config/magicnpcs-common.toml`** — a second config file, in `config/` rather than per world, for
  installation-level settings (see Migration).
- Four new decision records: [0002 casting-goal injection](docs/decisions/0002-casting-goal-injection.md),
  [0003 loadout source tiering](docs/decisions/0003-loadout-source-tiering.md),
  [0004 config split](docs/decisions/0004-config-split.md),
  [0005 out-of-combat support & tick cadence](docs/decisions/0005-out-of-combat-support-and-tick-cadence.md).

### Fixed
- **Mobs with built-in ranged AI never cast (witch, and modded equivalents).** The casting goal was
  injected at priority 2 declaring `Goal.Flag.LOOK`. `WrappedGoal.canBeReplacedBy` requires a
  *strictly* lower priority number, and `minecraft:witch` registers its `RangedAttackGoal` at priority
  2 with `MOVE, LOOK` — so the casting goal could never start while the witch had a target. The goal
  now declares **no** control flags by default and runs alongside native AI. It never needed the flag:
  it snaps its own rotation at cast time because `LookControl` applies too late. Restore the old
  behaviour with `general.castingGoalUsesLookFlag = true`.
- **Skeletons cast instead of shooting.** Same root cause, opposite outcome: the skeleton's bow goal
  sits at priority 4, so a LOOK-claiming casting goal at priority 2 preempted it on every decision. A
  bow skeleton now shoots *and* casts.
- **Support spells only fired after entering combat.** `canUse()` returned false whenever
  `getTarget()` was null, before any role check — one line that defeated the entire SUPPORT design.
- **`/magicnpcs school reroll` reported "0 NPCs" with no explanation.** It picked exactly one random
  school and gave up silently if that school had no castable spells — so the same command succeeded or
  failed run to run ("schools come and go from the random pool"). It now walks the whole shuffled
  allowed pool, excludes the mob's current school, and on total failure reports every school it tried
  and why each failed. The School Tome reports the same reasons.
- **Whole magic schools could never be assigned.** The school pool excluded every `LONG`-cast spell,
  even though 0.5.0 taught the casting goal to channel long casts correctly. Schools that skew
  long-cast were silently empty. `LONG` is now included by default via `schools.allowedCastTypes`;
  `CONTINUOUS` remains excluded (nothing drives a channel loop for a mob).
- **A school caster whose school later became empty regenerated mana forever.** If the caps were
  tightened after assignment, the mob got no casting goal but the tick handler still treated it as a
  caster. It is now marked a non-caster (recoverable with `school set`/`reroll`).
- **Villagers were permanently barred from magic schools.** `EntityJoinLevelEvent` fires while a
  villager's profession is still `minecraft:none`; that profession isn't in the profession→school map,
  and the failed roll was sticky — so under default config every naturally spawned villager was
  disqualified forever. Professionless villagers are now left alone and re-checked once they take a
  job. The same re-check makes `"profession"`-scoped loadouts apply to naturally spawned villagers.
- **A hostile caster in multiplayer silently never cast.** Every `Player` counted as a protected
  bystander, so a caster fighting player A refused to fire while player B stood near the firing line.
  Players are no longer bystanders by default (`targeting.protectBystanderPlayers`, default off), and
  the caster's own target is never treated as a bystander.
- **`enemies_within` counted cows.** The nearby-enemy count filtered on the adapter's `canCastAt`,
  which the default adapter answers `true` for everything — so an AoE condition fired in a pasture. It
  now uses a real hostility test (current target, anything targeting the caster, or an opposing
  monster/non-monster faction member that actually fights).
- **Friendly-fire protection never engaged for mobs tamed or teamed after spawn.** The adapter was
  resolved once in the goal's constructor; it is now refreshed periodically.
- **Pets blasted their litter-mates while their owner was offline.** The sibling check was nested
  inside `getOwner() != null`, and `getOwner()` returns null for an offline player. It compares owner
  UUIDs directly now.
- **Starting equipment was re-granted on every chunk reload.** Goals aren't persisted, so the loadout
  was re-applied on each load — with `only_if_empty: false` that replaced the mob's held item every
  time, and the global `spawnWithGearChance` path re-rolled until it eventually won. The roll is now
  recorded per NPC.
- **An interrupted wind-up replayed its telegraph on repeat.** A cast attempt aborted by the target
  ducking behind a block set no cooldown at all, so it restarted almost immediately.
- **Toggling `telegraphGlow` off mid-wind-up left a mob permanently glowing**, and clearing could strip
  a glow another mod had set. The goal now tracks whether it applied the glow itself.
- **The Iron's-AI path (`recruits.useIronsAI`) ignored the spell blacklist** and could be handed spells
  a mob can never cast; it also passed a null target, so every target-locked spell (`root`, `devour`,
  `wisp`) was silently rejected. It now applies the same filters as the built-in goal, passes the
  mob's target through, and falls back to the built-in goal if nothing survives filtering.
- **`"time": "day"` could never pass in the Nether or the End** (fixed-time dimensions report
  `isDay() == false` forever). The term is now skipped where there is no day/night cycle.
- **`recent_damage_window` above 100 silently behaved as 100** (vanilla clears `lastHurtByMob` then).
  It is clamped at parse time with a warning.
- **`/magicnpcs loadout entity` mutated the world it was inspecting** — it persisted a pool pick and
  drew from the mob's RNG. It is read-only now, and its "1 of N pooled" count reflects this mob's
  actual candidate set rather than every loadout declared for the type.

### Changed
- **Cooldowns and the decision interval now count real game ticks.** See Migration.
- **A datapack loadout beats a mod-jar loadout automatically.** Load-time precedence is now
  **source tier → `replace` → pool** (ADR 0003). The shipped `guardvillagers:guard` loadout no longer
  pools with a pack author's own guard JSON — theirs simply wins, with no `"replace": true` needed.
  `replace` keeps its exact 0.5.0 meaning for datapack-vs-datapack conflicts. The winning source and
  its pack are printed by `/magicnpcs loadout`.
- **The per-mob tick handler no longer resolves loadouts.** It ran full resolution — including a biome
  lookup and a raid query — twenty times a second for every mob in the world, and read (thereby
  creating) persistent NBT on each one. It now early-outs on the regen cadence first and asks the mob's
  own goal list, touching no NBT for non-casters.
- **Reading a mob's school no longer writes to it.** The accessor used to `put` an empty
  `magicnpcs{}` compound on every read, which — because Forge persists `ForgeData` once touched — wrote
  a compound to every mob on the server, permanently, on disk.
- **The friendly-fire corridor is scanned once per decision**, at the widest `safety_radius` among the
  surviving candidates, instead of once per spell with an unfiltered entity query.
- `/magicnpcs school set` and the School Tome now report a reason when an assignment fails.

### Migration
- **Cooldowns are ~2× faster until you re-tune.** `Mob#serverAiStep` only reaches a goal's `canUse()`
  on alternating ticks, and the cooldown/decision counters lived there — so every configured tick value
  behaved as roughly double. They are now absolute `tickCount` deadlines, accurate to ±1 tick. If your
  pack was balanced against the old behaviour, set `balance.cooldownMultiplier = 2.0` to reproduce it,
  or halve your explicit per-spell `"cooldown"` values' effective rate by doubling them.
- **`[compat]` and `general.debugLogging` moved to `config/magicnpcs-common.toml`.** That file applies
  to every world; the old per-world `magicnpcs-server.toml` copies are **still read for this release**
  (a toggle is on if either file enables it), so nothing resets on update. A one-time warning names any
  key still in the old location. The server-side copies are removed in 0.7.0.
- **Modpack authors:** `config/magicnpcs-common.toml` needs no `defaultconfigs/` copy. For the per-world
  `magicnpcs-server.toml`, put your file in `defaultconfigs/magicnpcs-server.toml` to seed every **new**
  world; an **existing** world needs it at `saves/<world>/serverconfig/magicnpcs-server.toml`. See the
  "Modpack authors" section of the README.
- **Datapacks that deliberately pooled with a shipped mod loadout will now win outright** instead of
  splitting per NPC. If you actually wanted the pooling, move your loadout into a resource pack the mod
  does not ship, or use `pool_weight` between your own variants.
- **`targeting.protectBystanders` no longer covers players** by default. Re-enable with
  `targeting.protectBystanderPlayers = true` if your pack wants casters to hold fire around any player.
- **`/magicnpcs school set` now honours `schools.allowedSchools`.** Naming a school outside that list
  used to work; it is now refused with a message saying why, so the config key means what it says. Add
  the school to `allowedSchools` if you want to assign it.
- No datapack field was removed or renamed; every 0.5.0 loadout parses unchanged.

### Tests
- New JUnit: `GoalContentionTest` (the vanilla flag/priority rule, with the witch and skeleton cases as
  fixtures), `SchoolRerollTest` (whole-pool retry, reasons on total failure, current-school exclusion),
  `LoadoutParseTest` (0.5.0 compatibility, the `enabled` off switch, `native_attack`, clamps),
  `PersistentDataTest` (reads never write), `AttackGoalsTest`, plus tier/`enabled` cases added to
  `LoadoutResolveTest` — 55 tests total.
- New runtime GameTests: `witchCastsAlongsideItsRangedGoal`, `skeletonShootsAndCasts`,
  `woundedCasterHealsOutOfCombat`, `fullHealthCasterNeverCastsOutOfCombat`,
  `attackSpellIsNeverCastWithoutATarget`, `cooldownIsMeasuredInRealGameTicks`.
- `bootSanity` still passes offline with neither Iron's nor Recruits installed.

## [0.5.0] — predictable overrides, broken-spell fixes, aimed casting, spell discovery

Predictability and pack-author control for Iron's casters. The bundled skeleton example no longer
ships as active jar data (so modpack datapacks own skeleton behaviour cleanly), datapacks can now
**explicitly override** a shipped loadout, and the long/target-locked spells that silently did
nothing for mobs — `root`, `devour`, `wisp`, `stomp` — now cast correctly. Plus the earlier 0.5.0
work: projectile spells fire **at** the target, commands to list spells and inspect/validate
loadouts, weighted starting gear, and documented cooldowns. Every new field is optional and backward
compatible, and the offline `bootSanity` GameTest still passes with neither Iron's nor Recruits.

### Added
- **`/magicnpcs spells [filter]`** — list the valid Iron's spell registry ids with school, rarity,
  default cooldown, cast type, and a mob-friendly hint (filter by substring). Read-only; available
  whenever Iron's is present. Backed by the new generated reference
  [`docs/irons_spell_ids.md`](docs/irons_spell_ids.md).
- **`/magicnpcs loadout entity <targets>` / `loadout id <entity_type>`** — show the resolved
  spellcaster loadout(s) for a mob or entity type: source datapack, pool/replace status, and per-spell
  level, weight, range, role, safety radius, resolved cooldown, compat category, and any reason a
  spell would be skipped (unknown/disabled id, needs a target, out of range). Op-only, read-only.
- **`/magicnpcs validate`** — scan all loaded `spellcasters/*.json` and report duplicate/pooled keys
  (with the exact "add `replace: true` to override" guidance), unknown/disabled spell ids, spells that
  need target data, and suspicious ranges (e.g. a forward ground-AoE like `stomp` with a long
  `max_range`). Built for OpenLoader/modpack authors.
- **`replace` loadout flag** — a root-level `"replace": true` makes a loadout override (clear) all
  other non-replace loadouts that share its effective key (`entity_type` + optional `profession`) at
  load time, instead of pooling with them. The explicit "my datapack wins" escape hatch on top of
  0.4.0's pooling.
- **Weighted starting equipment** — an optional per-loadout `equipment` block grants gear on spawn:
  `mainhand`/`offhand` weighted item lists (bare `"id"` or `{ "item", "weight" }`), plus `chance`
  (default 1.0) and `only_if_empty` (default true). Omit the block to keep the existing global
  `equipment.spawnWithGearChance` behaviour. Useful with `requireSpellFocus` to arm casters with a
  Pyrium Staff or other focus.
- **Mob-friendly spell guide** ([`docs/mob-friendly-spells.md`](docs/mob-friendly-spells.md)):
  curated projectile / self-support / melee / AoE / not-recommended categories, with example
  projectile- and melee-mob loadouts.
- **Cooldown documentation** in the README: explicit `cooldown` (ticks) vs `cooldown_multiplier`
  (scales the Iron's default — bigger = slower), the `minCooldownTicks` floor, 20 ticks = 1 s, and a
  worked Phantom `echoing_strikes` 5-second example.

### Fixed
- **Target-locked spells now work for mobs (`root`, `devour`, `wisp`).** These read a
  `TargetEntityCastData` target during `onCast`; Magic NPCs never set one, so they silently did
  nothing. The casting bridge now attaches the mob's target before the pre-cast check and cast.
- **Long (channelled) spells now complete (`root`, `wisp`, `stomp`).** These are `CastType.LONG`, but
  the mob path only ever fired a single immediate `onCast`. The goal now channels for the spell's
  Iron's cast time and then runs `onCast` + `onServerCastComplete`, so the spell resolves correctly.
- **Stomp fires forward.** As a `CastType.LONG` forward ground-AoE, `stomp` now channels and lands its
  AoE in front of the caster (which faces the target throughout the wind-up); `/magicnpcs validate`
  flags an unsuitably long `max_range`, and the docs recommend `max_range ≤ 5`, `safety_radius ~4`.
- **Unsupported spells are skipped, not mis-fired.** A spell a mob can't be given the data for
  (multi-target / player-only) is dropped from the loadout with a clear log line instead of casting
  into the void.
- **Aimed casting / stale projectile direction.** The casting goal relied on `LookControl`, whose
  rotation is applied *after* the goal runs — so on the instant (`windup = 0`) path a projectile
  spell fired in the caster's previous facing. The goal now snaps the caster's yaw/pitch (head **and**
  body) onto the target immediately before `onCast`, so spells launch on-aim regardless of wind-up.
- **Silent unknown spell ids.** A loadout referencing an unresolved spell id used to fail invisibly.
  It now logs a clear warning naming the file, entity, field, and bad id, and a bare id (no namespace)
  is auto-retried under `irons_spellbooks:` (so `devour` resolves to `irons_spellbooks:devour`).

### Changed
- **The bundled `minecraft:skeleton` loadout is no longer shipped as active jar data.** An active
  vanilla-mob default silently changed skeleton behaviour and pooled with (and override-fought) a
  modpack's own skeleton datapack. It now lives as a copy-paste example at
  [`docs/loadouts/examples/skeleton.json`](docs/loadouts/examples/skeleton.json). The shipped
  loadouts that remain (`recruit`, `bowman`, `crossbowman`, `captain`, `guard`) all target optional
  NPC mods, so they stay inert unless that mod is installed.
- **Override semantics are explicit and logged.** Multiple datapacks targeting one entity type still
  pool by default (0.4.0 behaviour), but a load-time warning now names the contributing sources, and
  the new `replace` flag gives deterministic override. `/magicnpcs validate` reports both.
- `NpcSpellAttackGoal.resolveCooldown` now delegates to a pure, unit-tested `CooldownResolver`
  (no behaviour change): explicit ticks > per-spell multiplier > global multiplier, always floored.

### Tests
- New JUnit tests: `LoadoutResolveTest` (pooling vs `replace` override, profession scoping),
  `SpellcasterLoadoutProviderTest` (the jar ships no active vanilla-mob loadout), `CooldownResolverTest`,
  and `WeightedItemPickTest`. New runtime GameTests: `devourCastsWithTargetData`,
  `longCastCompletesAfterCastTime` (root), `stompAoeFiresForward`, plus the earlier `windupAimsAtTarget`,
  `focusGateRequiresHeldFocus`, `bareSpellIdAutoNamespaces`, and `perSpellCastChanceZeroNeverCasts`.
  The two config-mutating GameTests run in isolated batches so they don't perturb the casting tests.

### Notes
- Fully backward compatible **for datapacks** — every loadout field is optional. **Migration for
  0.4.0 users:** Magic NPCs 0.4.0 shipped an active `minecraft:skeleton` example loadout; it has been
  removed from active jar data so modpack datapacks control skeleton behaviour cleanly. If you relied
  on vanilla skeletons casting, copy [`docs/loadouts/examples/skeleton.json`](docs/loadouts/examples/skeleton.json)
  into your own datapack. To make your datapack override a pooled/shipped loadout instead of stacking
  with it, add `"replace": true`. Use `/magicnpcs loadout` and `/magicnpcs validate` to see exactly
  what each mob resolves to.
- If you were confused by cooldowns on an older build: raising `cooldown_multiplier` *increases*
  cooldown; use a value below 1.0 to speed a spell up, or set an explicit `"cooldown"` in ticks.
- Spell ids and item ids are version-specific to your installed Iron's build; `/magicnpcs spells` and
  `/give` are the authoritative sources.

## [0.4.0] — reactive casting, telegraphs, contextual & pooled loadouts

Casters that read the moment and fit the pack: per-spell reactive conditions, a visible
cast "tell" during the wind-up, and loadouts that can be gated by world context or pooled
into per-NPC variants — on top of the cast-pacing/aimed-casting work below. Every addition
is opt-in and backward compatible; existing datapacks and configs are unchanged, shipped
loadouts regenerate byte-for-byte via `runData`, and the offline `bootSanity` GameTest
still passes with neither Iron's nor Recruits installed.

### Added
- **Reactive cast conditions** (per-spell `condition` block; master `reactive.enabled`). A
  loadout spell may gate itself on the situation: `self_hp_below` (panic shields/heals),
  `target_hp_below` (executes), `enemies_within`/`enemies_radius` (favour an AoE when
  swarmed), and `when_recently_hurt`/`recent_damage_window` (blink/retaliate when struck).
  For SUPPORT spells a condition replaces the default "cast when hurt" gate. A satisfied
  condition can also bias selection weight (`reactive.matchedConditionWeightBonus`, default
  1.0 = off) so the right tool is favoured. All vanilla logic — no extra dependency.
- **Cast telegraphs & school identity** (`[feedback]`). When a caster begins its attack
  wind-up it now plays a brief "tell" — server-spawned vanilla particles tinted by the
  spell's Iron's **school colour**, plus a charge sound — scaled by a danger tier (rarity +
  AoE size). Toggles: `feedback.telegraphs`, `feedback.schoolParticles`,
  `feedback.telegraphGlow`, `feedback.telegraphVolume`, `feedback.minDangerTier`.
  Dedicated-server-safe (broadcast to tracking clients); no-op when `castWindupTicks` is 0.
- **Contextual loadouts** (loadout-level `conditions` block). Gate a loadout by world
  context — `dimensions`, `biomes` (ids or `#tags`), `difficulties`, `time` (day/night),
  `min_y`/`max_y`, `require_raid`, `require_storm`, `moon_phases` — evaluated when the mob
  spawns/loads. Lets e.g. nether mobs cast fire, surface mobs cast only at night, or a
  variant appear only during a raid. Vanilla-only predicates.
- **Loadout pools / variety** (loadout-level `pool_weight`). Several loadouts may now target
  the same entity type (and profession); each NPC sticky-picks one by weight (persisted, so
  it does not re-roll on reload) — a skeleton can roll a fire-mage *or* an ice-mage variant.
  Profession-specific loadouts still win over generic ones; within the winning bucket the
  matching, condition-passing variants form the pool.

### Added (cast pacing & aimed casting)
- **Casting wind-up + continuous aim** (`targeting.castWindupTicks`, default 6; per-spell
  `windup`). Before an attack spell fires, the caster faces and **tracks** its target for
  the wind-up, re-checking line of sight/range each tick, and only casts if the target is
  still valid — fixing the old "look once, fire the same tick" behaviour that flung
  off-axis shots wide. `0` restores instant casting.
- **Per-spell cast chance** (`balance.castChance`, default 1.0; per-spell `cast_chance`):
  a [0..1] probability that a caster actually casts on each decision, so casters can
  "hesitate" instead of firing the instant a spell is eligible.
- **Per-spell cooldown override** (per-spell `cooldown` explicit ticks, or
  `cooldown_multiplier`; precedence: explicit > multiplier > global `cooldownMultiplier`)
  and a configurable floor `balance.minCooldownTicks` (default 20, formerly hard-coded).
- **GameTest** `castChanceZeroNeverCasts`: with `castChance` forced to 0 a skeleton never
  spends mana over a 100-tick window (skips offline like the other runtime tests). The
  existing `skeletonCastsMagicMissile` now also exercises the default wind-up path.

### Changed
- `NpcSpellAttackGoal` now runs across a short wind-up window (adds `tick()`/`stop()` and
  a re-validating `canContinueToUse()`) instead of casting instantly on activation.
- The 20-tick cooldown floor moved from a hard-coded constant to `balance.minCooldownTicks`.
- **Multiple loadouts for one entity type now form a pick-one pool** instead of "last file
  wins". If a pack previously relied on a duplicate silently overriding another, give the
  losing file a context `conditions` block or accept that both are now pooled.

### Fixed
- Added the missing config labels for `castChance`, `minCooldownTicks`, and `castWindupTicks`
  so every option now has an `en_us.json` translation key.
- `onRegisterCommands` no longer reads a config value before the server config is loaded
  (guarded with `ForgeConfigSpec.isLoaded()`) — a latent crash that surfaced once the dev
  runtime could load Iron's and reach command registration.

### Dev tooling
- The `-PdevRuntime` gametest/client now actually **runs Iron's + Recruits** in the named
  ForgeGradle workspace (previously impossible): Mixin is given ForgeGradle's SRG→named
  mapping (`mixin.env.refMapRemappingFile`) so Iron's production refmap resolves. The runtime
  stack loads from local `libs/` jars (Iron's 3.16.1 + `irons_lib`, GeckoLib, PlayerAnimator,
  Recruits). `runGameTestServer -PdevRuntime` runs the casting GameTests for real — the
  universal skeleton path passes (real `onCast`, mana spent). See `docs/dev-runtime.md`.

### Notes
- Fully backward compatible: loadout JSON fields are optional and inherit the matching
  global config default when omitted; existing packs and shipped loadouts are unchanged.
- Reactive `condition`s and loadout `conditions` use vanilla world/entity APIs only, so they
  evaluate without Iron's; telegraph particle colours/sounds come from Iron's schools (read
  in the `IronsBridge` seam) and degrade to a neutral tell when a school has none.
- The telegraph look, school-coloured particles, and live reactive/contextual behaviour are
  not runtime-verified in the build environment (no Iron's runtime); verify them in an
  instance with Iron's installed. Builds green and offline `bootSanity` passes.
- Iron's Spells 'n Spellbooks and Villager Recruits remain compile-only soft dependencies.

## [0.3.0] — review fixes, completed deferred systems & datapack docs

An independent review pass: correctness fixes, four previously-deferred systems
implemented, and a full datapack authoring guide. Builds green; `runData` and the offline
`bootSanity` GameTest pass. Runtime casting is unchanged from the proven 0.1.1 path.

### Added
- **Data generation** (`./gradlew runData`): the shipped loadouts and the
  `magicnpcs:spell_focuses` tag are now generated from Java (single source of truth) into
  `src/generated/resources`. The focus tag includes Iron's `#irons_spellbooks:school_focus`
  by default, so `requireSpellFocus` works out-of-the-box when Iron's is installed.
- **Profession-scoped loadouts:** a loadout may declare an optional `profession` to apply to
  only villagers of that profession (multiple loadouts per entity type; a profession-less one
  is the fallback). See `docs/loadouts/`.
- **School-aware spell focus** (`schools.schoolAwareFocus`, previously inert): with
  `requireSpellFocus` on, a school caster may satisfy it by holding a focus for its own Iron's
  school (the per-school `irons_spellbooks:<school>_focus` tag); spawn-with-gear prefers a
  school-appropriate focus.
- **Runtime casting GameTests** (`skeletonCastsMagicMissile`, `recruitCasts`,
  `recruitCastsWithIronsAi`): assert a real cast (mana spent) in a full Iron's runtime; they
  skip cleanly offline so `bootSanity` stays green.
- **Datapack authoring guide** in the README (complete pack skeleton with `pack_format` 15, an
  annotated multi-spell example, modded-mob and profession examples, the spell-focus tag, and
  explicit-loadout-vs-magic-school guidance) plus a datapack example in the CurseForge description.

### Fixed
- **`/magicnpcs school clear` and the Tome's sneak-clear are now sticky:** they mark the NPC a
  non-caster instead of resetting it, so it no longer re-rolls into a caster on the next chunk
  reload.
- **School re-assign/clear now removes the Iron's-AI goal too:** with `recruits.useIronsAI=true`,
  re-assigning or clearing a school via the command/Tome no longer leaves a stale/duplicate
  `WizardAttackGoal`.
- A villager whose rolled school yields no castable spells is now marked a non-caster instead of
  re-rolling (and re-failing) every join.
- Loadout numeric fields are clamped on load, and an invalid `role` reports a clear error.

### Changed
- Loadouts load as a list per entity type (to support `profession`); behaviour for existing
  profession-less loadouts is unchanged.

### Notes
- `recruits.useIronsAI` (off by default) delegates targeting/fleeing to Iron's, so the built-in
  line-of-sight, friendly-fire, Peaceful, and spell-focus gates do not apply in that mode (the
  cast still uses Magic NPCs' mana economy).
- Iron's Spells 'n Spellbooks and Villager Recruits remain compile-only soft dependencies.

## [0.2.0] — NPC compatibility, hardening & magic schools

A broad release-readiness pass plus a new per-NPC magic-school system. Builds green
and boots cleanly with or without Iron's/Recruits (offline GameTest `bootSanity`
passes); runtime casting is unchanged from the proven 0.1.1 path.

### Added
- **Magic schools for recruits & villagers.** Each individual recruit/villager can be
  assigned an Iron's school (fire, ice, lightning, holy, ender, blood, evocation,
  nature, eldritch). The spell pool is built **dynamically** from that school's enabled
  spells (filtered by rarity/level caps, INSTANT-only, and the allow/deny lists), so
  add-on spells are picked up automatically. Assignment is stored per-entity in
  persistent data and rolled once. See `docs/schools.md`.
  - Automatic on spawn — recruits by chance/rank/mode (`RANDOM`/`BY_TYPE`/`BY_RANK`),
    villagers by a profession→school map. Villagers only actually cast when they have a
    target (raids / guard mods), preserving vanilla passivity.
  - **`/magicnpcs school set|info|reroll|clear <targets> [school]`** command (perm-gated).
  - **School Tome** item — right-click an NPC to cycle its school, sneak to clear.
- **Generic owner/team friendly-fire protection** (`targeting.protectOwners`): a
  vanilla-only adapter (scoreboard teams + `OwnableEntity`) protects companion/pet/
  follower NPCs (e.g. Human Companions) and their owner with no hard dependency.
- **Generic bystander protection** (`targeting.protectBystanders`): attack spells avoid
  catching villagers, iron golems, players, and tamed pets in their line of fire.
- **Per-mod compat toggles** (`[compat]`, default off) gating datapack loadouts for
  Guard Villagers, MCA Reborn, MineColonies, Easy NPC, Human Companions, More Villagers,
  and VillagersPlus. A ready Guard Villagers loadout ships (inert until enabled); copy-
  paste examples for the rest are in `docs/loadouts/`.
- **Equipment options** (`[equipment]`): `requireSpellFocus` (NPC must hold an item in
  the `magicnpcs:spell_focuses` tag) and `spawnWithGearChance`.
- **Lang file** (`en_us.json`) with config labels + item text; item model reuses the
  vanilla enchanted-book texture (no third-party asset shipped).

### Changed
- **Casting hardening.** NPCs no longer cast while sleeping, dead/dying, removed, or
  AI-disabled; attack spells now require **line of sight** (`requireLineOfSight`); casting
  is suppressed on **Peaceful** (`peacefulDisablesCasting`); mana pools scale with world
  **difficulty** (`difficultyScaling`).
- **Recruits** now respect their command system — a recruit ordered to a passive/flee
  state will not cast.
- `bootSanity` GameTest now ships its `platform` structure and passes offline.

### Notes
- Iron's Spells 'n Spellbooks and Villager Recruits remain **compile-only** soft
  dependencies — neither is bundled. The 8 non-Recruits NPC mods are supported via
  config + datapack + generic vanilla-interface adapters (no API imports), so the mod
  loads safely whether or not they are installed.

## [0.1.1] — production-validated

No functional code changes from 0.1.0. Validated the runtime in a real Forge **47.4.16**
dedicated server (production/SRG space) with Iron's `1.20.1-3.15.x`, GeckoLib 4.8.3,
Curios 5.14.1+1.20.1, PlayerAnimator 1.0.2-rc1+1.20, and Recruits 1.15.0 installed:

- **Boots cleanly** — Iron's own mixins apply (the SRG-vs-named failure seen in the
  ForgeGradle *dev* runtime is dev-only), and our `AbstractRecruitEntity` mixin loads
  without error.
- **Casting executes:** a tagged skeleton (universal path) and a Villager Recruit
  (adapter path) both cast Magic Missile via `onCast(CastSource.MOB)` with correct mana
  deduction (`mana 100 → 90`, `80 → 70`).
- **Iron's-AI Mixin path works:** with `recruits.useIronsAI=true`, recruits cast via
  Iron's `WizardAttackGoal` (driven through the mixin's `initiateCastSpell`) — no crash.
- Build wiring: `forge_version=47.4.16`; a `-PdevRuntime` runtime-companion block (off by
  default; ships nothing). Default `./gradlew build` stays green + third-party-free.

## [0.1.0] — initial development build

First feature-complete build (Minecraft 1.20.1, Forge). Compiles and packages
cleanly; the full in-game casting pass is pending a dev runtime with Iron's and its
companions (see `docs/dev-runtime.md`).

### Added
- **Mod-agnostic casting core.** Datapack loadouts
  (`data/<ns>/spellcasters/*.json`) make any entity type a spellcaster; an injected
  AI goal selects spells by role/range/mana/cooldown and casts via Iron's
  `AbstractSpell.onCast(..., CastSource.MOB, ...)`. Mana pool + regen + per-spell
  cooldowns are managed by the mod (Iron's runs its economy only for players).
- **SUPPORT spells** self-cast when the caster drops below a health threshold.
- **Villager Recruits adapter** (soft-dep): rank-scaled mana (`getXpLevel()`),
  diplomacy-aware targeting via Recruits' `shouldAttack()`, and a **line-of-fire
  ally check**. Curated loadouts for `recruit`, `bowman`, `crossbowman`, `captain`.
- **Opt-in Iron's mob AI for recruits** (`recruits.useIronsAI`, default off): a
  duck-interface Mixin makes recruits `IMagicEntity` so Iron's `WizardAttackGoal`
  can drive them; the cast itself still routes through the proven path.
- **Server config** (`magicnpcs-server.toml`): global toggle, mana/cooldown/regen
  multipliers, decision interval, support threshold, friendly-fire toggle, spell
  allow/deny lists, and the Recruits options.
- **GameTest harness** (`runGameTestServer`) with an offline boot-sanity test.
- Docs: `README`, `docs/dev-runtime.md`, and ADR `docs/decisions/0001-irons-mob-casting.md`.

### Notes
- Iron's Spells 'n Spellbooks and Villager Recruits are **compile-only** soft
  dependencies — neither is bundled or redistributed.
- API verified by decompiling the target Iron's (3.15.x) and Recruits (1.15.0) jars.
