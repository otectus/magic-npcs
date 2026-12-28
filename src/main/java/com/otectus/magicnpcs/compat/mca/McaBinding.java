package com.otectus.magicnpcs.compat.mca;

import com.otectus.magicnpcs.MagicNpcs;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.player.Player;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Cached {@link MethodHandle} binding manifest for MCA Reborn 7.7.6+1.20.1 (§8 R10).
 *
 * <p>Probes {@code forge.net.conczin.mca.} (Forgix-merged universal Modrinth/CurseForge jar) then
 * {@code net.conczin.mca.} (unmerged dev jar) using {@code Class.forName(name, false, loader)} and
 * skipping synthetic bridge methods ({@code !m.isBridge()}) so covariant overrides like
 * {@code VillagerEntityMCA#getInteractions()} resolve deterministically.
 *
 * <p>If any mandatory identity or safety member fails to resolve, {@link #operational()} is false
 * and {@link #failureReason()} names the exact missing member so MCA mutations are quarantined
 * while bystander protection remains active.
 */
public final class McaBinding {

    private static final String[] PACKAGE_ROOTS = {
            "neoforge.net.conczin.mca.",
            "net.conczin.mca."
    };

    private final boolean operational;
    private final String resolvedRoot;
    private final String failureReason;

    // Classes
    final Class<?> villagerClass;
    final Class<?> zombieClass;

    // Enum / static constants
    final Object ageAdult;
    final Object choreNone;
    final Object moveStay;
    final Object moveFollow;
    final Object relMarriedPlayer;
    final Object relMarriedVillager;
    final Object traitAthletic;
    final Object traitLeftHanded;
    final Object traitTough;

    // Cached MethodHandles (exact parameter/return types)
    final MethodHandle mhGetProfessionId;
    final MethodHandle mhIsGuard;
    final MethodHandle mhGetMcaBrain;
    final MethodHandle mhGetVillagerBrain;
    final MethodHandle mhGetResidency;
    final MethodHandle mhGetTraits;
    final MethodHandle mhGetInteractions;
    final MethodHandle mhGetAgeState;

    final MethodHandle mhBrainGetCurrentJob;
    final MethodHandle mhBrainGetMoveState;
    final MethodHandle mhBrainIsPanicking;
    final MethodHandle mhBrainGetMoodValue;
    final MethodHandle mhBrainModifyMoodValue;
    final MethodHandle mhBrainGetPersonalityId;
    final MethodHandle mhBrainGetMemories;
    final MethodHandle mhBrainRewardHearts;

    final MethodHandle mhInteractionsGetPlayer;
    final MethodHandle mhMemoriesGetHearts;
    final MethodHandle mhResidencyGetHomeVillage;
    final MethodHandle mhVillageGetId;
    final MethodHandle mhVillageHasBuilding;

    final MethodHandle mhFamilyTreeGet;
    final MethodHandle mhFamilyTreeGetOrEmpty;
    final MethodHandle mhNodeIsDeceased;
    final MethodHandle mhNodePartner;
    final MethodHandle mhNodeRelState;
    final MethodHandle mhNodeIsParent;

    final MethodHandle mhGuardEnemiesIsGuardEnemy;
    final MethodHandle mhTraitsHasTrait;
    final MethodHandle mhConfigGetInstance;
    final MethodHandle mhConfigHeartsFriend;

    private McaBinding(boolean operational, String resolvedRoot, String failureReason,
                       Class<?> villagerClass, Class<?> zombieClass,
                       Object ageAdult, Object choreNone, Object moveStay, Object moveFollow,
                       Object relMarriedPlayer, Object relMarriedVillager,
                       Object traitAthletic, Object traitLeftHanded, Object traitTough,
                       MethodHandle mhGetProfessionId, MethodHandle mhIsGuard,
                       MethodHandle mhGetMcaBrain, MethodHandle mhGetVillagerBrain,
                       MethodHandle mhGetResidency, MethodHandle mhGetTraits,
                       MethodHandle mhGetInteractions, MethodHandle mhGetAgeState,
                       MethodHandle mhBrainGetCurrentJob, MethodHandle mhBrainGetMoveState,
                       MethodHandle mhBrainIsPanicking, MethodHandle mhBrainGetMoodValue,
                       MethodHandle mhBrainModifyMoodValue, MethodHandle mhBrainGetPersonalityId,
                       MethodHandle mhBrainGetMemories, MethodHandle mhBrainRewardHearts,
                       MethodHandle mhInteractionsGetPlayer, MethodHandle mhMemoriesGetHearts,
                       MethodHandle mhResidencyGetHomeVillage, MethodHandle mhVillageGetId,
                       MethodHandle mhVillageHasBuilding, MethodHandle mhFamilyTreeGet,
                       MethodHandle mhFamilyTreeGetOrEmpty, MethodHandle mhNodeIsDeceased,
                       MethodHandle mhNodePartner, MethodHandle mhNodeRelState,
                       MethodHandle mhNodeIsParent, MethodHandle mhGuardEnemiesIsGuardEnemy,
                       MethodHandle mhTraitsHasTrait, MethodHandle mhConfigGetInstance,
                       MethodHandle mhConfigHeartsFriend) {
        this.operational = operational;
        this.resolvedRoot = resolvedRoot;
        this.failureReason = failureReason;
        this.villagerClass = villagerClass;
        this.zombieClass = zombieClass;
        this.ageAdult = ageAdult;
        this.choreNone = choreNone;
        this.moveStay = moveStay;
        this.moveFollow = moveFollow;
        this.relMarriedPlayer = relMarriedPlayer;
        this.relMarriedVillager = relMarriedVillager;
        this.traitAthletic = traitAthletic;
        this.traitLeftHanded = traitLeftHanded;
        this.traitTough = traitTough;
        this.mhGetProfessionId = mhGetProfessionId;
        this.mhIsGuard = mhIsGuard;
        this.mhGetMcaBrain = mhGetMcaBrain;
        this.mhGetVillagerBrain = mhGetVillagerBrain;
        this.mhGetResidency = mhGetResidency;
        this.mhGetTraits = mhGetTraits;
        this.mhGetInteractions = mhGetInteractions;
        this.mhGetAgeState = mhGetAgeState;
        this.mhBrainGetCurrentJob = mhBrainGetCurrentJob;
        this.mhBrainGetMoveState = mhBrainGetMoveState;
        this.mhBrainIsPanicking = mhBrainIsPanicking;
        this.mhBrainGetMoodValue = mhBrainGetMoodValue;
        this.mhBrainModifyMoodValue = mhBrainModifyMoodValue;
        this.mhBrainGetPersonalityId = mhBrainGetPersonalityId;
        this.mhBrainGetMemories = mhBrainGetMemories;
        this.mhBrainRewardHearts = mhBrainRewardHearts;
        this.mhInteractionsGetPlayer = mhInteractionsGetPlayer;
        this.mhMemoriesGetHearts = mhMemoriesGetHearts;
        this.mhResidencyGetHomeVillage = mhResidencyGetHomeVillage;
        this.mhVillageGetId = mhVillageGetId;
        this.mhVillageHasBuilding = mhVillageHasBuilding;
        this.mhFamilyTreeGet = mhFamilyTreeGet;
        this.mhFamilyTreeGetOrEmpty = mhFamilyTreeGetOrEmpty;
        this.mhNodeIsDeceased = mhNodeIsDeceased;
        this.mhNodePartner = mhNodePartner;
        this.mhNodeRelState = mhNodeRelState;
        this.mhNodeIsParent = mhNodeIsParent;
        this.mhGuardEnemiesIsGuardEnemy = mhGuardEnemiesIsGuardEnemy;
        this.mhTraitsHasTrait = mhTraitsHasTrait;
        this.mhConfigGetInstance = mhConfigGetInstance;
        this.mhConfigHeartsFriend = mhConfigHeartsFriend;
    }

    private static McaBinding failed(String reason) {
        return failed(reason, null, null);
    }

    private static McaBinding failed(String reason, Class<?> villagerCls, Class<?> zombieCls) {
        return new McaBinding(false, null, reason,
                villagerCls, zombieCls, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null);
    }

    public boolean operational() { return operational; }
    public String resolvedRoot() { return resolvedRoot; }
    public String failureReason() { return failureReason; }

    /**
     * Probe MCA 7.7.6+1.20.1 classes and members using the supplied {@link ClassLoader}.
     * Set {@code resolveStaticValues} to false for pure bytecode signature verification in unit tests
     * without bootstrapping Minecraft registries, or true at live mod runtime!
     */
    public static McaBinding probe(ClassLoader loader, boolean resolveStaticValues) {
        String root = detectRoot(loader);
        if (root == null) {
            return failed("MCA Reborn 7.7.1+ package (neoforge.net.conczin.mca or net.conczin.mca) not found");
        }
        Class<?> villagerCls = null;
        Class<?> zombieCls = null;
        try {
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();
            villagerCls = load(loader, root + "entity.VillagerEntityMCA");
            try {
                zombieCls = load(loader, root + "entity.ZombieVillagerEntityMCA");
            } catch (ClassNotFoundException | LinkageError ex) {
                return failed(ex.getClass().getSimpleName() + ": " + ex.getMessage(), villagerCls, null);
            }
            Class<?> villagerLikeCls = load(loader, root + "entity.VillagerLike");
            Class<?> brainCls = load(loader, root + "entity.ai.brain.VillagerBrain");
            Class<?> cmdHandlerCls = load(loader, root + "entity.interaction.EntityCommandHandler");
            Class<?> memoriesCls = load(loader, root + "entity.ai.Memories");
            Class<?> residencyCls = load(loader, root + "entity.ai.Residency");
            Class<?> villageCls = load(loader, root + "server.world.data.Village");
            Class<?> familyTreeCls = load(loader, root + "server.world.data.FamilyTree");
            Class<?> familyNodeCls = load(loader, root + "server.world.data.FamilyTreeNode");
            Class<?> guardSensorCls = load(loader, root + "entity.ai.brain.sensor.GuardEnemiesSensor");
            Class<?> traitsCls = load(loader, root + "entity.ai.Traits");
            Class<?> traitInnerCls = load(loader, root + "entity.ai.Traits$Trait");
            Class<?> ageStateCls = load(loader, root + "entity.ai.relationship.AgeState");
            Class<?> choreCls = load(loader, root + "entity.ai.Chore");
            Class<?> moveStateCls = load(loader, root + "entity.ai.MoveState");
            Class<?> relStateCls = load(loader, root + "entity.ai.relationship.RelationshipState");
            Class<?> configCls = load(loader, root + "Config");

            // Bind every non-bridge exact method signature.
            MethodHandle mhGetProfessionId = unreflect(lookup, villagerCls, "getProfessionId", ResourceLocation.class);
            MethodHandle mhIsGuard = unreflect(lookup, villagerCls, "isGuard", boolean.class);
            MethodHandle mhGetMcaBrain = unreflect(lookup, villagerCls, "getMCABrain", Brain.class);
            MethodHandle mhGetVillagerBrain = unreflect(lookup, villagerCls, "getVillagerBrain", brainCls);
            MethodHandle mhGetResidency = unreflect(lookup, villagerCls, "getResidency", residencyCls);
            MethodHandle mhGetTraits = unreflect(lookup, villagerCls, "getTraits", traitsCls);
            MethodHandle mhGetInteractions = unreflect(lookup, villagerCls, "getInteractions", null);
            MethodHandle mhGetAgeState = unreflect(lookup, villagerLikeCls, "getAgeState", ageStateCls);

            MethodHandle mhBrainGetCurrentJob = unreflect(lookup, brainCls, "getCurrentJob", choreCls);
            MethodHandle mhBrainGetMoveState = unreflect(lookup, brainCls, "getMoveState", moveStateCls);
            MethodHandle mhBrainIsPanicking = unreflect(lookup, brainCls, "isPanicking", boolean.class);
            MethodHandle mhBrainGetMoodValue = unreflect(lookup, brainCls, "getMoodValue", int.class);
            MethodHandle mhBrainModifyMoodValue = unreflect(lookup, brainCls, "modifyMoodValue", void.class, int.class);
            MethodHandle mhBrainGetPersonalityId = unreflect(lookup, brainCls, "getPersonalityId", ResourceLocation.class);
            MethodHandle mhBrainGetMemories = unreflect(lookup, brainCls, "getMemories", Map.class);
            MethodHandle mhBrainRewardHearts = unreflect(lookup, brainCls, "rewardHearts", void.class, ServerPlayer.class, int.class);

            MethodHandle mhInteractionsGetPlayer = unreflect(lookup, cmdHandlerCls, "getInteractingPlayer", Optional.class);
            MethodHandle mhMemoriesGetHearts = unreflect(lookup, memoriesCls, "getHearts", int.class);
            MethodHandle mhResidencyGetHomeVillage = unreflect(lookup, residencyCls, "getHomeVillage", Optional.class);
            MethodHandle mhVillageGetId = unreflect(lookup, villageCls, "getId", int.class);
            MethodHandle mhVillageHasBuilding = unreflect(lookup, villageCls, "hasBuilding", boolean.class, String.class);

            MethodHandle mhFamilyTreeGet = unreflect(lookup, familyTreeCls, "get", familyTreeCls, ServerLevel.class);
            MethodHandle mhFamilyTreeGetOrEmpty = unreflect(lookup, familyTreeCls, "getOrEmpty", Optional.class, UUID.class);
            MethodHandle mhNodeIsDeceased = unreflect(lookup, familyNodeCls, "isDeceased", boolean.class);
            MethodHandle mhNodePartner = unreflect(lookup, familyNodeCls, "partner", UUID.class);
            MethodHandle mhNodeRelState = unreflect(lookup, familyNodeCls, "getRelationshipState", relStateCls);
            MethodHandle mhNodeIsParent = unreflect(lookup, familyNodeCls, "isParent", boolean.class, UUID.class);

            MethodHandle mhGuardEnemiesIsGuardEnemy = unreflect(lookup, guardSensorCls, "isGuardEnemy",
                    boolean.class, LivingEntity.class, LivingEntity.class);
            MethodHandle mhTraitsHasTrait = unreflect(lookup, traitsCls, "hasTrait", boolean.class, traitInnerCls);

            MethodHandle mhConfigGetInstance = unreflect(lookup, configCls, "getInstance", configCls);
            Field fHearts = configCls.getField("heartsToBeConsideredAsFriend");
            if (fHearts.getType() != int.class) {
                return failed("Config.heartsToBeConsideredAsFriend has unexpected type " + fHearts.getType(),
                        villagerCls, zombieCls);
            }
            MethodHandle mhConfigHeartsFriend = lookup.unreflectGetter(fHearts);

            // Verify enum constants / static Trait fields exist.
            Field fAgeAdult = ageStateCls.getField("ADULT");
            Field fChoreNone = choreCls.getField("NONE");
            Field fMoveStay = moveStateCls.getField("STAY");
            Field fMoveFollow = moveStateCls.getField("FOLLOW");
            Field fRelPlayer = relStateCls.getField("MARRIED_TO_PLAYER");
            Field fRelVillager = relStateCls.getField("MARRIED_TO_VILLAGER");
            Field fAthletic = traitsCls.getField("ATHLETIC");
            Field fLeftHanded = traitsCls.getField("LEFT_HANDED");
            Field fTough = traitsCls.getField("TOUGH");

            Object ageAdult = resolveStaticValues ? fAgeAdult.get(null) : null;
            Object choreNone = resolveStaticValues ? fChoreNone.get(null) : null;
            Object moveStay = resolveStaticValues ? fMoveStay.get(null) : null;
            Object moveFollow = resolveStaticValues ? fMoveFollow.get(null) : null;
            Object relPlayer = resolveStaticValues ? fRelPlayer.get(null) : null;
            Object relVillager = resolveStaticValues ? fRelVillager.get(null) : null;
            Object athletic = resolveStaticValues ? fAthletic.get(null) : null;
            Object leftHanded = resolveStaticValues ? fLeftHanded.get(null) : null;
            Object tough = resolveStaticValues ? fTough.get(null) : null;

            return new McaBinding(true, root, "",
                    villagerCls, zombieCls,
                    ageAdult, choreNone, moveStay, moveFollow, relPlayer, relVillager,
                    athletic, leftHanded, tough,
                    mhGetProfessionId, mhIsGuard, mhGetMcaBrain, mhGetVillagerBrain,
                    mhGetResidency, mhGetTraits, mhGetInteractions, mhGetAgeState,
                    mhBrainGetCurrentJob, mhBrainGetMoveState, mhBrainIsPanicking,
                    mhBrainGetMoodValue, mhBrainModifyMoodValue, mhBrainGetPersonalityId,
                    mhBrainGetMemories, mhBrainRewardHearts, mhInteractionsGetPlayer,
                    mhMemoriesGetHearts, mhResidencyGetHomeVillage, mhVillageGetId,
                    mhVillageHasBuilding, mhFamilyTreeGet, mhFamilyTreeGetOrEmpty,
                    mhNodeIsDeceased, mhNodePartner, mhNodeRelState, mhNodeIsParent,
                    mhGuardEnemiesIsGuardEnemy, mhTraitsHasTrait,
                    mhConfigGetInstance, mhConfigHeartsFriend);
        } catch (Throwable t) {
            return failed(t.getClass().getSimpleName() + ": " + t.getMessage(), villagerCls, zombieCls);
        }
    }

    private static String detectRoot(ClassLoader loader) {
        for (String root : PACKAGE_ROOTS) {
            try {
                Class.forName(root + "entity.VillagerEntityMCA", false, loader);
                return root;
            } catch (ClassNotFoundException | LinkageError ignored) {
                // Try next layout.
            }
        }
        return null;
    }

    private static Class<?> load(ClassLoader loader, String name) throws ClassNotFoundException {
        return Class.forName(name, false, loader);
    }

    /**
     * Find an exact non-bridge public method matching name, parameter types, and optional return type.
     */
    private static MethodHandle unreflect(MethodHandles.Lookup lookup, Class<?> owner, String name,
                                          Class<?> expectedReturn, Class<?>... params) throws Exception {
        Method chosen = null;
        for (Method m : owner.getMethods()) {
            if (!m.getName().equals(name) || m.isBridge() || m.isSynthetic()) {
                continue;
            }
            if (!java.util.Arrays.equals(m.getParameterTypes(), params)) {
                continue;
            }
            if (expectedReturn != null && !expectedReturn.isAssignableFrom(m.getReturnType())) {
                continue;
            }
            chosen = m;
            break;
        }
        if (chosen == null) {
            throw new NoSuchMethodException(owner.getName() + "#" + name + java.util.Arrays.toString(params));
        }
        return lookup.unreflect(chosen);
    }

    // --- Safe typed invocation wrappers ----------------------------------------------------------

    public boolean isVillagerEntity(Entity entity) {
        return villagerClass != null && villagerClass.isInstance(entity);
    }

    public boolean isZombieVillagerEntity(Entity entity) {
        return zombieClass != null && zombieClass.isInstance(entity);
    }

    public boolean isMcaEntity(Entity entity) {
        return isVillagerEntity(entity) || isZombieVillagerEntity(entity);
    }

    public boolean isAdult(Entity entity) {
        if (!operational || !isVillagerEntity(entity)) return false;
        try {
            Object age = mhGetAgeState.invoke(entity);
            return age != null && age == ageAdult;
        } catch (Throwable t) {
            logOnce("getAgeState", t);
            return false;
        }
    }

    public ResourceLocation getProfessionId(Entity entity) {
        if (!operational || !isVillagerEntity(entity)) return null;
        try {
            return (ResourceLocation) mhGetProfessionId.invoke(entity);
        } catch (Throwable t) {
            logOnce("getProfessionId", t);
            return null;
        }
    }

    public boolean isGuard(Entity entity) {
        if (!operational || !isVillagerEntity(entity)) return false;
        try {
            return (boolean) mhIsGuard.invoke(entity);
        } catch (Throwable t) {
            logOnce("isGuard", t);
            return false;
        }
    }

    @SuppressWarnings("unchecked")
    public Brain<?> getMcaBrain(Entity entity) {
        if (!operational || !isVillagerEntity(entity)) return null;
        try {
            return (Brain<?>) mhGetMcaBrain.invoke(entity);
        } catch (Throwable t) {
            logOnce("getMCABrain", t);
            return null;
        }
    }

    public Object getVillagerBrain(Entity entity) {
        if (!operational || !isVillagerEntity(entity)) return null;
        try {
            return mhGetVillagerBrain.invoke(entity);
        } catch (Throwable t) {
            logOnce("getVillagerBrain", t);
            return null;
        }
    }

    public boolean isDoingChore(Entity entity) {
        Object brain = getVillagerBrain(entity);
        if (brain == null) return true;
        try {
            Object job = mhBrainGetCurrentJob.invoke(brain);
            return job != null && job != choreNone;
        } catch (Throwable t) {
            logOnce("getCurrentJob", t);
            return true;
        }
    }

    public boolean isStaying(Entity entity) {
        Object brain = getVillagerBrain(entity);
        if (brain == null) return false;
        try {
            return mhBrainGetMoveState.invoke(brain) == moveStay;
        } catch (Throwable t) {
            logOnce("getMoveState", t);
            return false;
        }
    }

    public boolean isFollowingOrStaying(Entity entity) {
        Object brain = getVillagerBrain(entity);
        if (brain == null) return false;
        try {
            Object st = mhBrainGetMoveState.invoke(brain);
            return st == moveStay || st == moveFollow;
        } catch (Throwable t) {
            logOnce("getMoveState", t);
            return false;
        }
    }

    public boolean isPanicking(Entity entity) {
        Object brain = getVillagerBrain(entity);
        if (brain == null) return true;
        try {
            return (boolean) mhBrainIsPanicking.invoke(brain);
        } catch (Throwable t) {
            logOnce("isPanicking", t);
            return true;
        }
    }

    public int getMoodValue(Entity entity) {
        Object brain = getVillagerBrain(entity);
        if (brain == null) return 0;
        try {
            return (int) mhBrainGetMoodValue.invoke(brain);
        } catch (Throwable t) {
            logOnce("getMoodValue", t);
            return 0;
        }
    }

    public boolean modifyMoodValue(Entity entity, int delta) {
        Object brain = getVillagerBrain(entity);
        if (brain == null) return false;
        try {
            mhBrainModifyMoodValue.invoke(brain, delta);
            return true;
        } catch (Throwable t) {
            logOnce("modifyMoodValue", t);
            return false;
        }
    }

    public ResourceLocation getPersonalityId(Entity entity) {
        Object brain = getVillagerBrain(entity);
        if (brain == null) return null;
        try {
            return (ResourceLocation) mhBrainGetPersonalityId.invoke(brain);
        } catch (Throwable t) {
            logOnce("getPersonalityId", t);
            return null;
        }
    }

    /** Strictly read-only existing memory map lookup — NEVER calls getMemoriesForPlayer (§8 R10)! */
    @SuppressWarnings("unchecked")
    public int getHeartsReadOnly(Entity entity, UUID playerId) {
        Object brain = getVillagerBrain(entity);
        if (brain == null || playerId == null) return 0;
        try {
            Map<UUID, Object> map = (Map<UUID, Object>) mhBrainGetMemories.invoke(brain);
            if (map == null) return 0;
            Object mem = map.get(playerId);
            if (mem == null) return 0;
            return (int) mhMemoriesGetHearts.invoke(mem);
        } catch (Throwable t) {
            logOnce("getMemories", t);
            return 0;
        }
    }

    public boolean rewardHearts(Entity entity, ServerPlayer player, int amount) {
        Object brain = getVillagerBrain(entity);
        if (brain == null || player == null) return false;
        try {
            mhBrainRewardHearts.invoke(brain, player, amount);
            return true;
        } catch (Throwable t) {
            logOnce("rewardHearts", t);
            return false;
        }
    }

    @SuppressWarnings("unchecked")
    public Optional<Player> getInteractingPlayer(Entity entity) {
        if (!operational || !isVillagerEntity(entity)) return Optional.empty();
        try {
            Object handler = mhGetInteractions.invoke(entity);
            if (handler == null) return Optional.empty();
            Optional<Player> opt = (Optional<Player>) mhInteractionsGetPlayer.invoke(handler);
            return opt == null ? Optional.empty() : opt;
        } catch (Throwable t) {
            logOnce("getInteractingPlayer", t);
            return Optional.empty();
        }
    }

    public Optional<Object> getHomeVillage(Entity entity) {
        if (!operational || !isVillagerEntity(entity)) return Optional.empty();
        try {
            Object res = mhGetResidency.invoke(entity);
            if (res == null) return Optional.empty();
            @SuppressWarnings("unchecked")
            Optional<Object> v = (Optional<Object>) mhResidencyGetHomeVillage.invoke(res);
            return v == null ? Optional.empty() : v;
        } catch (Throwable t) {
            logOnce("getHomeVillage", t);
            return Optional.empty();
        }
    }

    public int getVillageId(Object village) {
        if (village == null) return -1;
        try {
            return (int) mhVillageGetId.invoke(village);
        } catch (Throwable t) {
            logOnce("Village.getId", t);
            return -1;
        }
    }

    public boolean villageHasBuilding(Object village, String buildingType) {
        if (village == null || buildingType == null) return false;
        try {
            return (boolean) mhVillageHasBuilding.invoke(village, buildingType);
        } catch (Throwable t) {
            logOnce("Village.hasBuilding", t);
            return false;
        }
    }

    /** Read-only non-creating FamilyTree check (§8 R10): non-deceased, current married or parent/child. */
    public boolean isImmediateFamily(ServerLevel level, UUID a, UUID b) {
        if (!operational || level == null || a == null || b == null || a.equals(b)) return false;
        try {
            Object tree = mhFamilyTreeGet.invoke(level);
            if (tree == null) return false;
            @SuppressWarnings("unchecked")
            Optional<Object> optA = (Optional<Object>) mhFamilyTreeGetOrEmpty.invoke(tree, a);
            @SuppressWarnings("unchecked")
            Optional<Object> optB = (Optional<Object>) mhFamilyTreeGetOrEmpty.invoke(tree, b);
            if (optA == null || optA.isEmpty() || optB == null || optB.isEmpty()) return false;
            Object nodeA = optA.get();
            Object nodeB = optB.get();
            if ((boolean) mhNodeIsDeceased.invoke(nodeA) || (boolean) mhNodeIsDeceased.invoke(nodeB)) {
                return false;
            }
            // Current married state with matching partner UUID (§8 R10: partner() alone can be historical!).
            Object stateA = mhNodeRelState.invoke(nodeA);
            if ((stateA == relMarriedPlayer || stateA == relMarriedVillager)
                    && b.equals(mhNodePartner.invoke(nodeA))) {
                return true;
            }
            Object stateB = mhNodeRelState.invoke(nodeB);
            if ((stateB == relMarriedPlayer || stateB == relMarriedVillager)
                    && a.equals(mhNodePartner.invoke(nodeB))) {
                return true;
            }
            // Direct parent/child link in either direction.
            return (boolean) mhNodeIsParent.invoke(nodeA, b) || (boolean) mhNodeIsParent.invoke(nodeB, a);
        } catch (Throwable t) {
            logOnce("FamilyTree", t);
            return false;
        }
    }

    public boolean isDeceasedInFamilyTree(ServerLevel level, UUID uuid) {
        if (!operational || level == null || uuid == null) return false;
        try {
            Object tree = mhFamilyTreeGet.invoke(level);
            if (tree == null) return false;
            @SuppressWarnings("unchecked")
            Optional<Object> opt = (Optional<Object>) mhFamilyTreeGetOrEmpty.invoke(tree, uuid);
            if (opt == null || opt.isEmpty()) return false;
            return (boolean) mhNodeIsDeceased.invoke(opt.get());
        } catch (Throwable t) {
            logOnce("FamilyTree.isDeceased", t);
            return false;
        }
    }

    public boolean isGuardEnemy(LivingEntity target, LivingEntity guard) {
        if (!operational || target == null) return false;
        try {
            return (boolean) mhGuardEnemiesIsGuardEnemy.invoke(target, guard);
        } catch (Throwable t) {
            logOnce("GuardEnemiesSensor.isGuardEnemy", t);
            return false;
        }
    }

    public boolean hasTrait(Entity entity, Object traitConstant) {
        if (!operational || !isVillagerEntity(entity) || traitConstant == null) return false;
        try {
            Object traits = mhGetTraits.invoke(entity);
            if (traits == null) return false;
            return (boolean) mhTraitsHasTrait.invoke(traits, traitConstant);
        } catch (Throwable t) {
            logOnce("Traits.hasTrait", t);
            return false;
        }
    }

    public int configFriendHearts() {
        if (!operational) return 40;
        try {
            Object cfg = mhConfigGetInstance.invoke();
            if (cfg == null) return 40;
            return Math.max(1, (int) mhConfigHeartsFriend.invoke(cfg));
        } catch (Throwable t) {
            logOnce("Config.heartsToBeConsideredAsFriend", t);
            return 40;
        }
    }

    private static final java.util.Set<String> LOGGED_ERRORS = java.util.Collections.synchronizedSet(new java.util.HashSet<>());

    private static void logOnce(String member, Throwable t) {
        if (LOGGED_ERRORS.add(member)) {
            MagicNpcs.LOGGER.warn("[magicnpcs] MCA Reborn binding call '{}' failed: {}", member, t.toString());
        }
    }
}
