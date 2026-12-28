package com.otectus.magicnpcs.core.assignment;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;

import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;

/**
 * Neutral service hooks allowing optional compat bridges (MCA Reborn, Mob Compatibility, Crime,
 * Kingdoms, Activities) to contribute identity, custody, proxy, trust, village, and authority checks
 * to {@code core/} without {@code core/} ever importing or linking an optional mod class.
 */
public final class HostPolicyHooks {

    private HostPolicyHooks() {}

    // --- Hook interfaces -------------------------------------------------------------------------

    /** MCA Reborn resident policy bridge (implemented by compat/mca). */
    public interface McaHook {
        /** True if entity is an actual MCA resident (male/female VillagerEntityMCA) or MCA zombie. */
        boolean isMcaEntity(Entity entity);

        /** True ONLY for living VillagerEntityMCA (excludes hostile ZombieVillagerEntityMCA). */
        default boolean isVillagerEntity(Entity entity) {
            return isMcaEntity(entity);
        }

        /** True ONLY for hostile ZombieVillagerEntityMCA. */
        default boolean isZombieVillagerEntity(Entity entity) {
            return false;
        }

        /** True ONLY for live adult VillagerEntityMCA (mca:male_villager or mca:female_villager). */
        boolean isVerifiedAdultResident(Mob mob);

        /** True when MCA is installed, enabled, and its identity/safety bindings resolved cleanly. */
        boolean isOperational();

        /** True when MCA is installed but its critical identity/safety binding failed (quarantined). */
        boolean isQuarantined();

        /** True if mob is an MCA guard or archer (isGuard()). */
        boolean isGuard(Mob mob);

        /** True if mob is an excluded special MCA profession (outlaw, mercenary, adventurer, cultist). */
        boolean isExcludedSpecialProfession(Mob mob);

        /** Current MCA profession id, or null. */
        ResourceLocation professionId(Mob mob);

        /** True if mob is currently blocked from training/casting by MCA duty (chore, panic, sleep, trade, dialogue). */
        String dutyBlocker(Mob mob, boolean forTraining, boolean forCombat);

        /** True if mob is in FOLLOW or STAY move state. */
        boolean isFollowingOrStaying(Mob mob);

        /** Effective MCA mood value, or 0 if unavailable. */
        int moodValue(Mob mob);

        /** Personality id (e.g. mca:peaceful, mca:anxious, mca:upbeat), or null. */
        ResourceLocation personalityId(Mob mob);

        /** Read-only existing hearts for player (missing means 0; NEVER creates memory!). */
        int readHeartsReadOnly(Mob mob, UUID playerId);

        /** Effective friend threshold F (>= 1), honouring server override or MCA Config. */
        int friendThreshold();

        /** True if player and mob share a live non-deceased immediate family link (married or parent/child). */
        boolean isImmediateFamily(ServerLevel level, Mob mob, UUID otherId);

        /** True if entity is currently interacting with the specified player in MCA dialogue/command handler. */
        boolean isInteractingWith(Mob mob, UUID playerId);

        /** Home village id scoped to the resident's current level, or empty. */
        OptionalInt homeVillageId(Mob mob);

        /** True if the resident's current home village has the completed building type ("library", "infirmary", "armory"). */
        boolean homeHasBuilding(Mob mob, String buildingType);

        /** True if both actors are in the same level and share the same present home village id. */
        boolean areSameVillageResidents(Mob helper, LivingEntity other);

        /** Resolve MCA guard brain attack target, or verified vanilla fallback when brain target is empty. */
        LivingEntity resolveGuardCombatTarget(Mob guard);

        /** True if MCA's GuardEnemiesSensor accepts target as a guard enemy. */
        boolean isGuardEnemy(Mob guard, LivingEntity target);

        /** True if mob is currently deceased in MCA FamilyTree (for revival validation). */
        boolean isDeceasedInFamilyTree(ServerLevel level, UUID uuid);

        /** Award lesson hearts once via MCA VillagerBrain.rewardHearts(player, amount). */
        boolean rewardLessonHearts(Mob teacher, ServerPlayer player, int hearts);

        /** Award rescue mood once via MCA VillagerBrain.modifyMoodValue(delta). */
        boolean modifyMood(Mob helper, int delta);

        /** Virtual & opt-in MCA traits for loadout npc_traits conditions. */
        Set<ResourceLocation> virtualTraits(Mob mob);
    }

    /** MCA: Mob Compatibility safety bridge (proxies, surrender, redemption). */
    public interface MobCompatHook {
        boolean isQuarantined();
        boolean isProxy(Entity entity);
        boolean isSurrendered(Entity entity);
        boolean isCalmlySurrendered(Entity entity);
        boolean isRetaliating(Entity entity);
        boolean isRedeemedCharacter(Entity entity);
    }

    /** MCA: Crime custody & physical restraint bridge. */
    public interface CrimeHook {
        boolean isQuarantined();
        boolean isInCustodyOrRestrained(MinecraftServer server, UUID uuid);
    }

    /** MCA: Kingdoms settlement military-site authority bridge. */
    public interface KingdomsHook {
        /**
         * Result of checking Kingdoms authority at a guard's position.
         *
         * @param blocked        true if the edit must be refused
         * @param reasonKey      translation key explaining the refusal
         * @param settlementId   canonical settlement UUID if found (for commit re-verification)
         */
        record GuardAuthority(boolean blocked, String reasonKey, UUID settlementId) {
            public static final GuardAuthority ALLOW = new GuardAuthority(false, null, null);
        }

        /**
         * Read-only snapshot of a player's effective MCA: Kingdoms settlement authority at a position,
         * backed by {@code dev.otectus.mcakingdoms.api.authority.SettlementAuthorityView}.
         */
        record SettlementAuthority(
                boolean available,
                boolean settlementFound,
                UUID settlementId,
                String settlementName,
                String actingRole,
                boolean hasLocalAuthority,
                boolean hasRealmAuthority,
                boolean canManageMilitarySites
        ) {
            public static final SettlementAuthority UNAVAILABLE =
                    new SettlementAuthority(false, false, null, "", "NONE", false, false, false);
            public static final SettlementAuthority NO_SETTLEMENT =
                    new SettlementAuthority(true, false, null, "", "NONE", false, false, false);
        }

        GuardAuthority checkGuardEditAuthority(ServerPlayer player, ServerLevel level, BlockPos pos);

        /** Entity-aware guard edit authority check (prefers home settlement over transient position). */
        default GuardAuthority checkGuardEditAuthority(ServerPlayer player, ServerLevel level, Mob guard) {
            return checkGuardEditAuthority(player, level, guard == null ? BlockPos.ZERO : guard.blockPosition());
        }

        /** Query full read-only settlement authority for role-appropriate mage commissioning (1.0.0). */
        default SettlementAuthority queryAuthority(ServerPlayer player, ServerLevel level, BlockPos pos) {
            return SettlementAuthority.UNAVAILABLE;
        }

        /** Entity-aware settlement authority query (prefers home settlement over transient position). */
        default SettlementAuthority queryAuthority(ServerPlayer player, ServerLevel level, Mob subject) {
            return queryAuthority(player, level, subject == null ? BlockPos.ZERO : subject.blockPosition());
        }
    }

    /** MCA: Activities mutual participation bridge (SE-011 / XM-007). */
    public interface ActivitiesHook {
        /** True if {@code entity} is currently participating in an active MCA: Activities session. */
        boolean isInActivity(LivingEntity entity);
    }

    /** Iron's Spellbooks neutral runtime hook so core/ can inspect/validate/apply without importing Iron's. */
    public interface IronsHook {
        boolean isLoaded();
        boolean isNativeMagicEntity(Entity entity);
        boolean hasManaAttributes(Mob mob);
        double currentMana(Mob mob);
        double maxMana(Mob mob);
        boolean isCasting(Mob mob);
        boolean holdsSpellFocus(Mob mob);
        boolean holdsSchoolFocus(Mob mob, ResourceLocation schoolId);
        boolean isSpellRegistered(ResourceLocation id);
        boolean isSpellAllowedAndCastable(ResourceLocation id);
        ResourceLocation canonicalSpellId(ResourceLocation id);
        /** Valid allowed schools that contain a usable spell matching {@code spellId}. */
        java.util.List<ResourceLocation> compatibleSchoolsForSpell(Mob mob, ResourceLocation spellId);
        /** Preview up to 4 localized spell names for a school on this mob (read-only, zero RNG/writes). */
        java.util.List<String> previewSchoolSpells(Mob mob, ResourceLocation schoolId, int limit);
        /** Check if a school currently produces at least one usable entry for this mob. */
        boolean isSchoolUsable(Mob mob, ResourceLocation schoolId);
        /** Current effective active spell ids installed on this mob (canonical). */
        Set<ResourceLocation> effectiveInstalledSpells(Mob mob);
        /**
         * True when {@code mob} uses a generated or manual school whose filtered pool allows
         * substituting {@code spellId} into its last sampled slot without breaking civilian sole support (§6 R07).
         */
        boolean canSubstituteLessonSpellInCurrentSchool(Mob mob, ResourceLocation spellId);
        /** Apply a school transactionally; returns true if committed. */
        boolean applyManualSchool(Mob mob, ResourceLocation schoolId, com.otectus.magicnpcs.api.event.MagicNpcSchoolChangedEvent.ChangeSource source);
        /** Stop casting manually (school=none, manual=true). */
        void stopManualCasting(Mob mob, com.otectus.magicnpcs.api.event.MagicNpcSchoolChangedEvent.ChangeSource source);
        /** Return to AUTO and reconcile. */
        void returnToAuto(Mob mob, com.otectus.magicnpcs.api.event.MagicNpcSchoolChangedEvent.ChangeSource source);
        /** Trigger immediate reconcile for a single mob (e.g. after lesson equip/remove). */
        void reconcileNow(Mob mob, com.otectus.magicnpcs.core.caster.ReconcileReason reason);
        /** Snapshot current Iron's mana into durable economy record. */
        void snapshotEconomy(Mob mob);
    }

    // --- Volatile registered hook singletons -----------------------------------------------------

    private static volatile McaHook mcaHook;
    private static volatile MobCompatHook mobCompatHook;
    private static volatile CrimeHook crimeHook;
    private static volatile KingdomsHook kingdomsHook;
    private static volatile ActivitiesHook activitiesHook;
    private static volatile IronsHook ironsHook;

    public static void setMcaHook(McaHook hook) { mcaHook = hook; }
    public static Optional<McaHook> mca() { return Optional.ofNullable(mcaHook); }

    public static void setMobCompatHook(MobCompatHook hook) { mobCompatHook = hook; }
    public static Optional<MobCompatHook> mobCompat() { return Optional.ofNullable(mobCompatHook); }

    public static void setCrimeHook(CrimeHook hook) { crimeHook = hook; }
    public static Optional<CrimeHook> crime() { return Optional.ofNullable(crimeHook); }

    public static void setKingdomsHook(KingdomsHook hook) { kingdomsHook = hook; }
    public static Optional<KingdomsHook> kingdoms() { return Optional.ofNullable(kingdomsHook); }

    public static void setActivitiesHook(ActivitiesHook hook) { activitiesHook = hook; }
    public static Optional<ActivitiesHook> activities() { return Optional.ofNullable(activitiesHook); }

    public static void setIronsHook(IronsHook hook) { ironsHook = hook; }
    public static Optional<IronsHook> irons() { return Optional.ofNullable(ironsHook); }

    public static void clearForTest() {
        mcaHook = null;
        mobCompatHook = null;
        crimeHook = null;
        kingdomsHook = null;
        activitiesHook = null;
        ironsHook = null;
    }
}
