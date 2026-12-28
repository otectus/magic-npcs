package com.otectus.magicnpcs.compat.mca;

import com.otectus.magicnpcs.config.MagicNpcsConfig;
import com.otectus.magicnpcs.core.assignment.HostPolicyHooks;
import com.otectus.magicnpcs.core.caster.NpcActivityMarkers;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.player.Player;

import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;

/**
 * Neutral {@link HostPolicyHooks.McaHook} implementation backed by {@link McaBinding} (§8 R10–R12).
 */
public final class McaResidentView implements HostPolicyHooks.McaHook {

    public static final ResourceLocation MALE_VILLAGER = ResourceLocation.fromNamespaceAndPath("mca", "male_villager");
    public static final ResourceLocation FEMALE_VILLAGER = ResourceLocation.fromNamespaceAndPath("mca", "female_villager");
    public static final ResourceLocation PEACEFUL_PERSONALITY = ResourceLocation.fromNamespaceAndPath("mca", "peaceful");

    private static final Set<ResourceLocation> EXCLUDED_PROFESSIONS = Set.of(
            ResourceLocation.fromNamespaceAndPath("mca", "outlaw"),
            ResourceLocation.fromNamespaceAndPath("mca", "mercenary"),
            ResourceLocation.fromNamespaceAndPath("mca", "adventurer"),
            ResourceLocation.fromNamespaceAndPath("mca", "cultist")
    );

    private static final ResourceLocation PROF_ARCHER = ResourceLocation.fromNamespaceAndPath("mca", "archer");

    private final McaBinding binding;

    public McaResidentView(McaBinding binding) {
        this.binding = binding;
    }

    public McaBinding binding() {
        return binding;
    }

    @Override
    public boolean isMcaEntity(Entity entity) {
        return binding.isMcaEntity(entity);
    }

    @Override
    public boolean isVillagerEntity(Entity entity) {
        return binding.isVillagerEntity(entity);
    }

    @Override
    public boolean isZombieVillagerEntity(Entity entity) {
        return binding.isZombieVillagerEntity(entity);
    }

    /**
     * Strictly verifies BOTH live {@code VillagerEntityMCA} class AND registry id
     * {@code mca:male_villager}/{@code mca:female_villager} AND {@code AgeState.ADULT} (§8 R10).
     */
    @Override
    public boolean isVerifiedAdultResident(Mob mob) {
        if (mob == null || !binding.operational() || !binding.isVillagerEntity(mob)) {
            return false;
        }
        ResourceLocation type = EntityType.getKey(mob.getType());
        if (!MALE_VILLAGER.equals(type) && !FEMALE_VILLAGER.equals(type)) {
            return false;
        }
        return binding.isAdult(mob);
    }

    @Override
    public boolean isOperational() {
        return binding.operational();
    }

    @Override
    public boolean isQuarantined() {
        return !binding.operational();
    }

    @Override
    public boolean isGuard(Mob mob) {
        return isVerifiedAdultResident(mob) && !isExcludedSpecialProfession(mob) && binding.isGuard(mob);
    }

    @Override
    public boolean isExcludedSpecialProfession(Mob mob) {
        ResourceLocation prof = professionId(mob);
        return prof != null && EXCLUDED_PROFESSIONS.contains(prof);
    }

    @Override
    public ResourceLocation professionId(Mob mob) {
        return binding.getProfessionId(mob);
    }

    /**
     * Exact §8 R10 duty priority: invalid/converted/sleeping/riding/trading/dialogue/panicking/chore,
     * plus combat/recently-hurt for training and active bow/crossbow pull for combat!
     */
    @Override
    public String dutyBlocker(Mob mob, boolean forTraining, boolean forCombat) {
        if (mob == null || !isVerifiedAdultResident(mob)) {
            return "message.magicnpcs.unavailable";
        }
        if (mob.isSleeping() || mob.isPassenger() || mob.isNoAi()) {
            return "message.magicnpcs.teacher.busy";
        }
        if (mob instanceof AbstractVillager av && av.isTrading()) {
            return "message.magicnpcs.teacher.busy";
        }
        if (binding.getInteractingPlayer(mob).isPresent()) {
            return "message.magicnpcs.teacher.busy";
        }
        if (binding.isDoingChore(mob)) {
            return "message.magicnpcs.teacher.busy";
        }
        // Mutual MCA: Activities coordination (SE-011 / XM-007): yield during training and calm
        // support when resident is in an active activity, while preserving emergency combat defense
        // and fire self-extinguish.
        if (shouldYieldToActivity(isInMcaActivity(mob), forTraining, forCombat, mob.isOnFire())) {
            return "message.magicnpcs.teacher.busy";
        }
        // Panic blocks training, combat, and ordinary support; allow emergency self-extinguish when
        // fire itself triggered the villager's panic brain activity (Stop, drop and roll, §6 R07).
        if (binding.isPanicking(mob) && (forTraining || forCombat || !mob.isOnFire())) {
            return "message.magicnpcs.teacher.busy";
        }
        if (forTraining) {
            if (mob.getTarget() != null || resolveGuardCombatTarget(mob) != null) {
                return "message.magicnpcs.teacher.busy";
            }
            if (mob.hurtTime > 0 || (mob.getLastHurtByMobTimestamp() > 0
                    && (mob.tickCount - mob.getLastHurtByMobTimestamp()) <= 60)) {
                return "message.magicnpcs.teacher.busy";
            }
        }
        if (forCombat && (mob.isUsingItem() || mob.swinging)) {
            // Host is currently drawing a bow/crossbow or attacking: wait rather than conflict (§8 R10).
            return "message.magicnpcs.teacher.busy";
        }
        return null;
    }

    /**
     * Pure activity-yield rule (SE-011 / XM-007): training and calm support yield to an active
     * MCA: Activities session, whereas emergency combat defense and fire self-extinguish do not.
     */
    static boolean shouldYieldToActivity(boolean inActivity, boolean forTraining, boolean forCombat, boolean onFire) {
        return inActivity && (forTraining || (!forCombat && !onFire));
    }

    private static boolean isInMcaActivity(Mob mob) {
        if (mob == null || !MagicNpcsConfig.integrationActivitiesEnabled()) {
            return false;
        }
        if (NpcActivityMarkers.isInMcaActivity(mob)) {
            return true;
        }
        return HostPolicyHooks.activities().map(h -> h.isInActivity(mob)).orElse(false);
    }

    @Override
    public boolean isFollowingOrStaying(Mob mob) {
        return binding.isFollowingOrStaying(mob);
    }

    public boolean isStaying(Mob mob) {
        return binding.isStaying(mob);
    }

    @Override
    public int moodValue(Mob mob) {
        return binding.getMoodValue(mob);
    }

    @Override
    public ResourceLocation personalityId(Mob mob) {
        return binding.getPersonalityId(mob);
    }

    @Override
    public int readHeartsReadOnly(Mob mob, UUID playerId) {
        return binding.getHeartsReadOnly(mob, playerId);
    }

    @Override
    public int friendThreshold() {
        int override = MagicNpcsConfig.mcaFriendThresholdOverride();
        if (override >= 1) {
            return override;
        }
        return Math.max(1, binding.configFriendHearts());
    }

    @Override
    public boolean isImmediateFamily(ServerLevel level, Mob mob, UUID otherId) {
        if (mob == null || otherId == null) return false;
        return binding.isImmediateFamily(level, mob.getUUID(), otherId);
    }

    @Override
    public boolean isInteractingWith(Mob mob, UUID playerId) {
        if (mob == null || playerId == null) return false;
        Optional<Player> p = binding.getInteractingPlayer(mob);
        return p.isPresent() && playerId.equals(p.get().getUUID());
    }

    @Override
    public OptionalInt homeVillageId(Mob mob) {
        Optional<Object> v = binding.getHomeVillage(mob);
        if (v.isEmpty()) return OptionalInt.empty();
        int id = binding.getVillageId(v.get());
        return id >= 0 ? OptionalInt.of(id) : OptionalInt.empty();
    }

    @Override
    public boolean homeHasBuilding(Mob mob, String buildingType) {
        if (!MagicNpcsConfig.mcaBuildingBenefits()) {
            return false;
        }
        Optional<Object> v = binding.getHomeVillage(mob);
        return v.isPresent() && binding.villageHasBuilding(v.get(), buildingType);
    }

    @Override
    public boolean areSameVillageResidents(Mob helper, LivingEntity other) {
        if (helper == null || other == null || helper.level() != other.level()) {
            return false;
        }
        if (!binding.isVillagerEntity(helper) || !binding.isVillagerEntity(other)) {
            return false;
        }
        OptionalInt hVid = homeVillageId(helper);
        if (hVid.isEmpty()) return false;
        Optional<Object> oV = binding.getHomeVillage(other);
        if (oV.isEmpty()) return false;
        int oId = binding.getVillageId(oV.get());
        return oId >= 0 && oId == hVid.getAsInt();
    }

    /**
     * Exact §8 R10 combat target policy:
     * - Guards only, not {@code mca:peaceful};
     * - Read {@code MemoryModuleType.ATTACK_TARGET} from MCA brain;
     * - Vanilla {@code mob.getTarget()} allowed ONLY when brain has none AND {@code GuardEnemiesSensor.isGuardEnemy(target, guard)};
     * - Conflicting brain vs vanilla target blocks the shot;
     * - Excludes players, MCA/vanilla villagers, pets, surrendered, proxies, non-Enemy.
     */
    @Override
    public LivingEntity resolveGuardCombatTarget(Mob guard) {
        if (!isGuard(guard)) {
            return null;
        }
        if (PEACEFUL_PERSONALITY.equals(personalityId(guard))) {
            return null;
        }
        Brain<?> brain = binding.getMcaBrain(guard);
        LivingEntity brainTarget = null;
        if (brain != null) {
            brainTarget = brain.getMemory(MemoryModuleType.ATTACK_TARGET).orElse(null);
        }
        LivingEntity vanillaTarget = guard.getTarget();

        LivingEntity chosen;
        if (brainTarget != null) {
            if (vanillaTarget != null && vanillaTarget != brainTarget) {
                return null; // Conflicting targets block shot (§8 R10).
            }
            chosen = brainTarget;
        } else if (vanillaTarget != null && binding.isGuardEnemy(vanillaTarget, guard)) {
            chosen = vanillaTarget;
        } else {
            return null;
        }
        return isLegalGuardHostile(guard, chosen) ? chosen : null;
    }

    public boolean isLegalGuardHostile(Mob guard, LivingEntity target) {
        if (target == null || !target.isAlive() || target.isRemoved()
                || target.level() != guard.level() || target == guard) {
            return false;
        }
        if (target instanceof Player || target instanceof AbstractVillager || binding.isVillagerEntity(target)) {
            return false;
        }
        if (target instanceof TamableAnimal ta && ta.isTame()) {
            return false;
        }
        if (!(target instanceof Enemy)) {
            return false;
        }
        if (HostPolicyHooks.mobCompat().map(h -> h.isProxy(target)
                || h.isSurrendered(target) || h.isCalmlySurrendered(target)).orElse(false)) {
            return false;
        }
        return binding.isGuardEnemy(target, guard);
    }

    @Override
    public boolean isGuardEnemy(Mob guard, LivingEntity target) {
        return isLegalGuardHostile(guard, target);
    }

    @Override
    public boolean isDeceasedInFamilyTree(ServerLevel level, UUID uuid) {
        return binding.isDeceasedInFamilyTree(level, uuid);
    }

    @Override
    public boolean rewardLessonHearts(Mob teacher, ServerPlayer player, int hearts) {
        if (hearts <= 0 || !isVerifiedAdultResident(teacher)) return false;
        return binding.rewardHearts(teacher, player, hearts);
    }

    @Override
    public boolean modifyMood(Mob helper, int delta) {
        if (delta == 0 || !isVerifiedAdultResident(helper)) return false;
        return binding.modifyMoodValue(helper, delta);
    }

    /**
     * Virtual & opt-in non-sensitive traits for loadout {@code conditions.npc_traits} (§11 R09):
     * {@code magicnpcs:resident/adult}, {@code magicnpcs:role/{guard,archer,civilian}},
     * {@code magicnpcs:home/{library,infirmary,armory}}, {@code magicnpcs:trait/{athletic,left_handed,tough}}.
     */
    @Override
    public Set<ResourceLocation> virtualTraits(Mob mob) {
        if (!isVerifiedAdultResident(mob)) {
            return Set.of();
        }
        Set<ResourceLocation> out = new LinkedHashSet<>();
        out.add(ResourceLocation.fromNamespaceAndPath("magicnpcs", "resident/adult"));
        if (binding.isGuard(mob)) {
            ResourceLocation prof = binding.getProfessionId(mob);
            if (PROF_ARCHER.equals(prof)) {
                out.add(ResourceLocation.fromNamespaceAndPath("magicnpcs", "role/archer"));
            } else {
                out.add(ResourceLocation.fromNamespaceAndPath("magicnpcs", "role/guard"));
            }
        } else if (!isExcludedSpecialProfession(mob)) {
            out.add(ResourceLocation.fromNamespaceAndPath("magicnpcs", "role/civilian"));
        }
        Optional<Object> v = binding.getHomeVillage(mob);
        if (v.isPresent()) {
            if (binding.villageHasBuilding(v.get(), "library")) {
                out.add(ResourceLocation.fromNamespaceAndPath("magicnpcs", "home/library"));
            }
            if (binding.villageHasBuilding(v.get(), "infirmary")) {
                out.add(ResourceLocation.fromNamespaceAndPath("magicnpcs", "home/infirmary"));
            }
            if (binding.villageHasBuilding(v.get(), "armory")) {
                out.add(ResourceLocation.fromNamespaceAndPath("magicnpcs", "home/armory"));
            }
        }
        if (binding.hasTrait(mob, binding.traitAthletic)) {
            out.add(ResourceLocation.fromNamespaceAndPath("magicnpcs", "trait/athletic"));
        }
        if (binding.hasTrait(mob, binding.traitLeftHanded)) {
            out.add(ResourceLocation.fromNamespaceAndPath("magicnpcs", "trait/left_handed"));
        }
        if (binding.hasTrait(mob, binding.traitTough)) {
            out.add(ResourceLocation.fromNamespaceAndPath("magicnpcs", "trait/tough"));
        }
        return Set.copyOf(out);
    }
}
