package com.otectus.magicnpcs.compat.mca;

import com.otectus.magicnpcs.config.MagicNpcsConfig;
import com.otectus.magicnpcs.core.adapter.NpcAdapter;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.monster.ZombieVillager;
import net.minecraft.world.entity.npc.AbstractVillager;

import java.util.Optional;
import java.util.Set;

/**
 * Dedicated MCA Reborn {@link NpcAdapter} (priority 120, before Recruits &amp; generic adapters)
 * (§8 R10–R11).
 *
 * <p>Applies to every MCA resident regardless of {@code compat.mca}, so turning {@code compat.mca}
 * off suppresses casting and training while ALWAYS preserving bystander safety and
 * {@link MovementPolicy#PINNED}.
 */
public final class McaAdapter implements NpcAdapter {

    private static final ResourceLocation FRAMEWORK_ID = ResourceLocation.fromNamespaceAndPath("mca", "resident");

    private final McaResidentView view;

    public McaAdapter(McaResidentView view) {
        this.view = view;
    }

    @Override
    public int priority() {
        return 120;
    }

    @Override
    public boolean appliesTo(Mob mob) {
        return mob != null && view.isMcaEntity(mob);
    }

    @Override
    public Optional<ResourceLocation> frameworkId() {
        return Optional.of(FRAMEWORK_ID);
    }

    @Override
    public boolean canCastNow(Mob mob) {
        if (!MagicNpcsConfig.isMcaCompatEnabled() || !view.isOperational()) {
            return false;
        }
        if (!view.isVerifiedAdultResident(mob) || view.isExcludedSpecialProfession(mob)) {
            return false;
        }
        return view.dutyBlocker(mob, false, true) == null;
    }

    @Override
    public boolean canSupportCastNow(Mob mob) {
        if (!MagicNpcsConfig.isMcaCompatEnabled() || !view.isOperational()) {
            return false;
        }
        if (!view.isVerifiedAdultResident(mob) || view.isExcludedSpecialProfession(mob)) {
            return false;
        }
        // Calm in-place support stays permitted during STAY/FOLLOW (§8 R10).
        return view.dutyBlocker(mob, false, false) == null;
    }

    @Override
    public boolean canCastAt(Mob caster, LivingEntity target) {
        if (!view.isGuard(caster)) {
            return false; // Civilians NEVER cast offensive spells even with a manual school (§8 R10)!
        }
        if (McaResidentView.PEACEFUL_PERSONALITY.equals(view.personalityId(caster))) {
            return false; // mca:peaceful opts out of added attacks (§8 R11).
        }
        return view.isLegalGuardHostile(caster, target);
    }

    @Override
    public boolean tracksAllies() {
        return true;
    }

    @Override
    public boolean isAlly(Mob caster, LivingEntity other) {
        if (other == null || other == caster) {
            return false;
        }
        // Hostile undead zombie villagers (both vanilla and MCA ZombieVillagerEntityMCA) are never allies (SE-007).
        if (other instanceof ZombieVillager || view.isZombieVillagerEntity(other)) {
            return false;
        }
        // Always protect living MCA residents (adults & children) and vanilla villagers from village magic.
        return view.isVillagerEntity(other) || other instanceof AbstractVillager;
    }

    @Override
    public MovementPolicy movementPolicy(Mob mob) {
        // §8 R10: Never redirect MCA villager navigation or install movement goals.
        return MovementPolicy.PINNED;
    }

    @Override
    public boolean isHoldingPosition(Mob mob) {
        return view.isStaying(mob);
    }

    @Override
    public Set<ResourceLocation> traits(Mob mob) {
        return view.virtualTraits(mob);
    }
}
