package com.otectus.magicnpcs.integration.irons;

import com.otectus.magicnpcs.api.event.MagicNpcCastEvent;
import com.otectus.magicnpcs.core.caster.CastIntent;
import com.otectus.magicnpcs.core.caster.RecipientPolicy;
import com.otectus.magicnpcs.core.loadout.LoadoutEntry;
import io.redspace.ironsspellbooks.api.spells.AbstractSpell;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.Level;

/**
 * Immutable normalized cast request shared by AI, detached scripts, Easy NPC actions, and CustomNPCs
 * (R04, R05, A06, A07).
 *
 * <p>Strictly separates {@link #intent()}, {@link #recipient()} (null for {@code SELF}, the ally for
 * {@code ALLY}, the enemy for {@code ATTACK}), and optional {@link #hostileContext()} (never passed
 * into a self or ally session!).
 */
public record CastRequest(
        Mob caster,
        LivingEntity target,
        AbstractSpell spell,
        ResourceLocation canonicalId,
        ResourceLocation requestedId,
        int level,
        MagicNpcCastEvent.CastSource source,
        boolean selfCast,
        CastIntent intent,
        LivingEntity hostileContext,
        ResourceKey<Level> levelKey,
        LoadoutEntry entry,
        double clearanceRadius,
        long expectedPlanRevision,
        String activeLessonActionKey
) {

    /** Detached author-only attack default clearance floor (§7 R04). */
    public static final double DEFAULT_DETACHED_CLEARANCE = 1.5D;

    /** Back-compat 8-arg constructor. */
    public CastRequest(Mob caster, LivingEntity target, AbstractSpell spell,
                       ResourceLocation canonicalId, ResourceLocation requestedId,
                       int level, MagicNpcCastEvent.CastSource source, boolean selfCast) {
        this(caster, target, spell, canonicalId, requestedId, level, source, selfCast,
                selfCast ? CastIntent.SELF : CastIntent.ATTACK, null,
                caster == null || caster.level() == null ? null : caster.level().dimension(),
                null, DEFAULT_DETACHED_CLEARANCE, -1L, null);
    }

    /** Back-compat factory for external/script callers: null target = SELF, non-null = ATTACK. */
    public static CastRequest of(Mob caster, LivingEntity target, ResourceLocation spellId, int level,
                                 MagicNpcCastEvent.CastSource source) {
        if (caster == null || spellId == null) {
            return null;
        }
        AbstractSpell spell = IronsBridge.getSpell(spellId);
        if (spell == null) {
            return null;
        }
        return of(caster, target, spell, spellId, level, source);
    }

    /** Back-compat factory for resolved spells. */
    public static CastRequest of(Mob caster, LivingEntity target, AbstractSpell spell,
                                 ResourceLocation requestedId, int level,
                                 MagicNpcCastEvent.CastSource source) {
        ResourceLocation canonical = spell.getSpellResource();
        ResourceLocation canonId = canonical == null ? requestedId : canonical;
        CastIntent inferred;
        if (target == null) {
            RecipientPolicy.Rule rule = RecipientPolicy.ruleFor(canonId);
            inferred = rule.defaultSupportIntent() == CastIntent.SELF_AREA
                    ? CastIntent.SELF_AREA : CastIntent.SELF;
        } else {
            inferred = CastIntent.ATTACK;
        }
        return ofIntent(caster, inferred, inferred == CastIntent.SELF || inferred == CastIntent.SELF_AREA ? null : target,
                null, spell, requestedId, level, source, null, DEFAULT_DETACHED_CLEARANCE, -1L, null);
    }

    /**
     * Full intent-explicit factory splitting actual recipient from hostile context (A06 / R04).
     */
    public static CastRequest ofIntent(Mob caster, CastIntent intent, LivingEntity recipient,
                                       LivingEntity hostileContext, AbstractSpell spell,
                                       ResourceLocation requestedId, int level,
                                       MagicNpcCastEvent.CastSource source,
                                       LoadoutEntry entry, double clearanceRadius,
                                       long expectedPlanRevision, String activeLessonActionKey) {
        if (caster == null || spell == null || intent == null) {
            return null;
        }
        ResourceLocation canonical = spell.getSpellResource();
        ResourceLocation canonId = canonical == null ? requestedId : canonical;
        // For SELF and SELF_AREA, actual recipient is ALWAYS null (never leak combat target into session!).
        LivingEntity actualRecipient = (intent == CastIntent.SELF || intent == CastIntent.SELF_AREA)
                ? null : recipient;
        return new CastRequest(
                caster,
                actualRecipient,
                spell,
                canonId,
                requestedId == null ? canonId : requestedId,
                boundLevel(spell, level),
                source,
                intent == CastIntent.SELF || intent == CastIntent.SELF_AREA,
                intent,
                hostileContext,
                caster.level() == null ? null : caster.level().dimension(),
                entry,
                Math.max(0.0D, Double.isFinite(clearanceRadius) ? clearanceRadius : DEFAULT_DETACHED_CLEARANCE),
                expectedPlanRevision,
                activeLessonActionKey);
    }

    /** Clamp to the spell's own declared [minLevel, maxLevel] range. */
    public static int boundLevel(AbstractSpell spell, int level) {
        int min = Math.max(1, spell.getMinLevel());
        int max = Math.max(min, spell.getMaxLevel());
        return Math.max(min, Math.min(level, max));
    }

    /** Actual entity published in public events (null for SELF/SELF_AREA, ally for ALLY, enemy for ATTACK). */
    public LivingEntity recipient() {
        return target;
    }

    public boolean levelWasBounded(int requestedLevel) {
        return requestedLevel != level;
    }

    public CastRequest withTarget(LivingEntity newTarget) {
        CastIntent nextIntent = (newTarget == null) ? CastIntent.SELF : intent;
        return new CastRequest(caster, newTarget, spell, canonicalId, requestedId, level, source,
                newTarget == null, nextIntent, hostileContext, levelKey, entry, clearanceRadius,
                expectedPlanRevision, activeLessonActionKey);
    }

    public boolean isAlias() {
        return requestedId != null && !requestedId.equals(canonicalId);
    }

    public String describe() {
        return isAlias() ? requestedId + " (" + canonicalId + ")" : String.valueOf(canonicalId);
    }
}
