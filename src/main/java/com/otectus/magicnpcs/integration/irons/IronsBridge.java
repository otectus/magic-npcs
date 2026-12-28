package com.otectus.magicnpcs.integration.irons;

import com.otectus.magicnpcs.MagicNpcs;
import com.otectus.magicnpcs.config.MagicNpcsConfig;
import com.otectus.magicnpcs.core.SpellInfo;
import com.otectus.magicnpcs.core.diag.CastTelemetry;
import com.otectus.magicnpcs.core.feedback.TelegraphInfo;
import com.otectus.magicnpcs.core.spell.SpellIdSuggestions;
import com.otectus.magicnpcs.core.spell.SpellSupportResolver;
import io.redspace.ironsspellbooks.api.magic.MagicData;
import io.redspace.ironsspellbooks.api.registry.AttributeRegistry;
import io.redspace.ironsspellbooks.api.registry.SchoolRegistry;
import io.redspace.ironsspellbooks.api.registry.SpellRegistry;
import io.redspace.ironsspellbooks.api.spells.AbstractSpell;
import io.redspace.ironsspellbooks.api.spells.CastType;
import io.redspace.ironsspellbooks.api.spells.SchoolType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.tags.TagKey;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.item.Item;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The single seam to Iron's Spellbooks for the universal (mod-agnostic) casting
 * path. Every Iron's import in the mod lives in this {@code integration.irons}
 * package, which is only classloaded when Iron's is present (wired by
 * {@link IronsIntegration} behind {@code IronsCompat.isLoaded()}).
 *
 * <p>Per ADR 0001: {@code CastSource.MOB} neither consumes mana nor respects
 * cooldown in Iron's, and Iron's does not regenerate a foreign mob's mana — so
 * this class owns the mana economy (deduct on cast, periodic regen) itself.
 */
public final class IronsBridge {
    /** Item tag of "spell focuses" (staves/spellbooks/etc.) an NPC may need to hold to cast. */
    public static final TagKey<Item> SPELL_FOCUSES =
            TagKey.create(Registries.ITEM, ResourceLocation.fromNamespaceAndPath("magicnpcs", "spell_focuses"));

    /**
     * {@code path -> namespaces} over the whole spell registry, built once on first use. Backs the
     * "did you mean" suggestions: with add-ons installed, several mods register the same path, so a
     * bare id or a wrong namespace has a plausible correction that the resolver must never take by
     * itself.
     */
    private static volatile Map<String, List<String>> pathIndex;

    private IronsBridge() {}

    /** @return the lazily built {@code path -> namespaces} index of every registered spell. */
    public static Map<String, List<String>> pathIndex() {
        Map<String, List<String>> index = pathIndex;
        if (index != null) {
            return index;
        }
        Map<String, List<String>> built = new LinkedHashMap<>();
        for (AbstractSpell spell : SpellRegistry.REGISTRY) {
            if (spell == null || spell == SpellRegistry.none()) {
                continue;
            }
            ResourceLocation id = spell.getSpellResource();
            if (id == null) {
                continue;
            }
            built.computeIfAbsent(id.getPath(), k -> new ArrayList<>()).add(id.getNamespace());
        }
        index = Map.copyOf(built);
        pathIndex = index;
        return index;
    }

    /** Drop cached registry indexes on datapack reload or server reset. */
    public static void invalidateCaches() {
        pathIndex = null;
    }

    /** @return true if the caster holds an item in the {@link #SPELL_FOCUSES} tag in either hand. */
    public static boolean holdsSpellFocus(LivingEntity caster) {
        return caster.getItemInHand(InteractionHand.MAIN_HAND).is(SPELL_FOCUSES)
                || caster.getItemInHand(InteractionHand.OFF_HAND).is(SPELL_FOCUSES);
    }

    /**
     * @return true if the caster holds, in either hand, an item that is a focus for the
     *         given Iron's school (Iron's {@code SchoolType.isFocus}, backed by per-school
     *         {@code irons_spellbooks:<school>_focus} item tags). Backs the optional
     *         {@code schools.schoolAwareFocus} relaxation of the held-focus requirement.
     */
    public static boolean holdsSchoolFocus(LivingEntity caster, ResourceLocation schoolId) {
        SchoolType school = SchoolRegistry.getSchool(schoolId);
        if (school == null) {
            return false;
        }
        return school.isFocus(caster.getItemInHand(InteractionHand.MAIN_HAND))
                || school.isFocus(caster.getItemInHand(InteractionHand.OFF_HAND));
    }

    /** @return the Iron's per-school focus item tag for {@code schoolId}, or {@code null} if unknown. */
    public static TagKey<Item> schoolFocusTag(ResourceLocation schoolId) {
        SchoolType school = SchoolRegistry.getSchool(schoolId);
        return school == null ? null : school.getFocus();
    }

    /**
     * Build a vanilla-only {@link TelegraphInfo} for a spell: the caster's wind-up "tell" is
     * tinted by the spell's Iron's school colour and given a danger tier from rarity + AoE size.
     * The only place Iron's school colour/sound are read; returns plain data so the spawner stays
     * Iron's-free.
     */
    public static TelegraphInfo telegraphFor(AbstractSpell spell, int level, double safetyRadius) {
        SchoolType school = spell.getSchoolType();
        Vector3f color = school != null ? school.getTargetingColor() : null;
        float r = color != null ? color.x() : 0.8f;
        float g = color != null ? color.y() : 0.8f;
        float b = color != null ? color.z() : 1.0f;
        SoundEvent castSound = school != null ? school.getCastSound() : null;
        if (castSound == null) {
            castSound = SoundEvents.EVOKER_PREPARE_ATTACK;
        }
        ResourceLocation soundId = BuiltInRegistries.SOUND_EVENT.getKey(castSound);
        int tier = Math.min(4, spell.getRarity(level).getValue() + (safetyRadius >= 3.0 ? 1 : 0));
        return new TelegraphInfo(r, g, b, soundId, tier);
    }

    /**
     * Resolve a loadout spell id to an Iron's spell, or {@code null} if unknown/unregistered. A bare
     * id (no namespace) parses to the {@code minecraft} namespace, which is never a spell; as a
     * convenience we retry such ids under {@code irons_spellbooks} so e.g. {@code devour} resolves
     * to {@code irons_spellbooks:devour}.
     */
    public static AbstractSpell getSpell(ResourceLocation id) {
        AbstractSpell spell = SpellRegistry.getSpell(id);
        if ((spell == null || spell == SpellRegistry.none()) && "minecraft".equals(id.getNamespace())) {
            spell = SpellRegistry.getSpell(ResourceLocation.fromNamespaceAndPath("irons_spellbooks", id.getPath()));
        }
        return (spell == null || spell == SpellRegistry.none()) ? null : spell;
    }

    /**
     * The one identity a spell has, whatever an author wrote.
     *
     * <p>{@link #getSpell} accepts more than one spelling of the same spell — a bare {@code devour}
     * and {@code minecraft:devour} both resolve to {@code irons_spellbooks:devour}. Through 0.9.0 the
     * rest of the mod then carried the author's spelling around: cooldowns were keyed by it, retained
     * keys were compared against it and cast events published it. So the two spellings were two
     * spells. A loadout listing both got two independent cooldowns for one spell, and a script that
     * used the canonical id could fire a spell the AI had just put on cooldown (roadmap MN-005).
     *
     * @return {@code spell.getSpellResource()} for a resolvable id; the input unchanged for an
     *         unknown one, so an unresolvable id stays visible in diagnostics as what was written
     *         rather than silently becoming something else
     */
    public static ResourceLocation canonicalId(ResourceLocation id) {
        if (id == null) {
            return null;
        }
        AbstractSpell spell = getSpell(id);
        ResourceLocation canonical = spell == null ? null : spell.getSpellResource();
        return canonical == null ? id : canonical;
    }

    /**
     * Log a single clear warning that a loadout referenced a spell id that doesn't resolve to any
     * registered Iron's spell — naming the datapack file, entity type, the {@code spell} field, and
     * the bad id, with a hint to run {@code /magicnpcs spells}. Common cause: a missing
     * {@code irons_spellbooks:} namespace or a wrong path (e.g. {@code fangward} vs {@code fang_ward}).
     */
    public static void warnUnknownSpell(ResourceLocation source, ResourceLocation entityType, ResourceLocation spellId) {
        String hint = SpellIdSuggestions.suggest(pathIndex(), spellId.toString())
                .map(s -> " (" + s + ")")
                .orElse("");
        MagicNpcs.LOGGER.warn(
                "Loadout {} ({}): unknown spell id '{}' in a 'spell' field — skipping it.{} "
                        + "Run /magicnpcs spells to list valid ids.",
                source != null ? source : "<in-code>", entityType, spellId, hint);
    }

    /**
     * Snapshot every registered Iron's spell as Iron's-free {@link SpellInfo} rows, sorted by id,
     * for the {@code /magicnpcs spells} command and the generated reference. {@code mobFriendly} is no
     * longer the "is it INSTANT?" heuristic it was through 0.6.1 — it is the reviewed manifest verdict,
     * so the command's tick marks now mean "Magic NPCs has verified a mob gets this spell's designed
     * behaviour" rather than "it happens to resolve in one tick" (audit SPI-002).
     */
    public static List<SpellInfo> listSpells() {
        List<SpellInfo> out = new ArrayList<>();
        for (AbstractSpell spell : SpellRegistry.REGISTRY) {
            if (spell == null || spell == SpellRegistry.none()) {
                continue;
            }
            ResourceLocation spellId = spell.getSpellResource();
            if (spellId == null) {
                continue; // an addon spell with no registry id: skip it rather than NPE the whole list
            }
            SchoolType school = spell.getSchoolType();
            String schoolPath = school != null && school.getId() != null ? school.getId().getPath() : "";
            CastType castType = spell.getCastType();
            out.add(new SpellInfo(
                    spellId.toString(),
                    schoolPath,
                    spell.getRarity(1).name(),
                    spell.getSpellCooldown(),
                    castType != null ? castType.name() : "NONE",
                    SpellCompat.supportOf(spell) == SpellCompat.Support.SUPPORTED,
                    SpellCompat.provenanceOf(spell).name(),
                    SpellCompat.categoryName(spell),
                    !MagicNpcsConfig.isAllowed(spellId.toString())));
        }
        out.sort((a, b) -> a.id().compareTo(b.id()));
        return out;
    }

    /**
     * Resolve a loadout spell id to an Iron's-free {@link com.otectus.magicnpcs.core.SpellDiagnostic}
     * for the {@code /magicnpcs loadout} and {@code /magicnpcs validate} commands: whether the id
     * exists/is enabled, its mob-cast category and cast type, and whether it needs a target. Bare ids
     * are auto-namespaced exactly as {@link #getSpell} does.
     */
    public static com.otectus.magicnpcs.core.SpellDiagnostic diagnose(String rawId) {
        ResourceLocation id = ResourceLocation.tryParse(rawId);
        AbstractSpell spell = id == null ? null : getSpell(id);
        if (spell == null) {
            Optional<String> suggestion = SpellIdSuggestions.suggest(pathIndex(), rawId);
            return new com.otectus.magicnpcs.core.SpellDiagnostic(rawId, false, false,
                    "UNKNOWN", "NONE", "UNSUPPORTED", false,
                    "no spell with this id is registered", false, 0,
                    SpellSupportResolver.Provenance.UNVERIFIED.name(), suggestion.orElse(null));
        }
        SpellCompat.Support support = SpellCompat.supportOf(spell);
        CastType castType = spell.getCastType();
        return new com.otectus.magicnpcs.core.SpellDiagnostic(
                spell.getSpellResource().toString(),
                true,
                spell.isEnabled(),
                SpellCompat.categoryName(spell),
                castType != null ? castType.name() : "NONE",
                support.name(),
                SpellCompat.castableByMob(spell),
                support == SpellCompat.Support.SUPPORTED ? null : SpellCompat.unsupportedReason(spell),
                SpellCompat.requiresTargetEntity(spell),
                spell.getSpellCooldown(),
                SpellCompat.provenanceOf(spell).name(),
                support == SpellCompat.Support.SUPPORTED ? null : SpellCompat.fixHint(spell));
    }

    public static boolean canAfford(LivingEntity caster, AbstractSpell spell, int level) {
        int cost = SpellCompat.manaCost(spell, level);
        return cost < Integer.MAX_VALUE && MagicData.getPlayerMagicData(caster).getMana() >= cost;
    }

    /**
     * @return Iron's <em>effective</em> cast time (ticks) for a channelled spell on this caster, or 0
     *         for an instant one. Effective, not raw: the raw {@code getCastTime} ignores every
     *         caster-side cast-time modifier Iron's applies, so the mod's wind-up drifted out of step
     *         with the channel it was pacing.
     */
    public static int castTime(AbstractSpell spell, int level, LivingEntity caster) {
        return SpellCompat.effectiveCastTime(spell, level, caster);
    }

    /**
     * The blacklist/whitelist verdict for a <em>resolved</em> spell, which is the only form the cast
     * path checks. Callers that filter loadout entries must use this rather than testing the raw
     * datapack id, or a bare id like {@code magic_missile} passes their filter and is then refused at
     * cast time — leaving the mob to replay its wind-up forever.
     */
    public static boolean isAllowedSpell(AbstractSpell spell) {
        ResourceLocation id = spell.getSpellResource();
        return id == null || MagicNpcsConfig.isAllowed(id.toString());
    }

    /**
     * @return the caster's current mana. Iron's-free callers (commands, the Easy NPC dialog
     *         conditions) need this without importing {@code MagicData}, which is the whole point of
     *         this bridge.
     */
    public static float currentMana(LivingEntity caster) {
        return MagicData.getPlayerMagicData(caster).getMana();
    }

    /** @return true if {@code entity} is a native Iron's Spellbooks {@code IMagicEntity} caster. */
    public static boolean isNativeMagicEntity(net.minecraft.world.entity.Entity entity) {
        return entity instanceof io.redspace.ironsspellbooks.api.entity.IMagicEntity;
    }

    /**
     * Snapshot a managed mob's current live Iron's mana into {@link com.otectus.magicnpcs.core.persistence.FieldRecords}
     * so unloading/restarting cannot reset mana scarcity (R08 / A10). Never snapshots native Iron's casters.
     */
    public static void snapshotEconomy(net.minecraft.world.entity.Mob caster) {
        if (caster == null || isNativeMagicEntity(caster)
                || !(caster.level() instanceof net.minecraft.server.level.ServerLevel sl)) {
            return;
        }
        com.otectus.magicnpcs.core.persistence.FieldRecords records =
                com.otectus.magicnpcs.core.persistence.FieldRecords.get(sl);
        if (records == null || records.isReadOnly()) {
            return;
        }
        com.otectus.magicnpcs.core.persistence.FieldRecords.EconomyRecord econ =
                records.peekEconomy(caster.getUUID());
        if (econ == null) {
            return;
        }
        float current = MagicData.getPlayerMagicData(caster).getMana();
        if (Float.isFinite(current)) {
            double clamped = Math.max(0.0D, current);
            if (!econ.initialized() || Math.abs(econ.lastManagedMana() - clamped) > 0.01D) {
                econ.setLastManagedMana(clamped);
                records.markModified();
                CastTelemetry.recordEconomySnapshot(true);
            } else {
                CastTelemetry.recordEconomySnapshot(false);
            }
        } else {
            CastTelemetry.recordEconomySnapshot(false);
        }
    }

    /**
     * First-activation mana setup that respects durable {@link com.otectus.magicnpcs.core.persistence.FieldRecords}
     * snapshots (R08 / A10): if this actor already has a persisted mana snapshot, rehydrate and clamp it
     * to {@code maxMana} (no free refill on reload/unload!); only on true first-ever activation fill to max.
     */
    public static void initOrRehydrateMana(net.minecraft.world.entity.Mob caster, double maxMana) {
        if (caster == null || isNativeMagicEntity(caster)) {
            return;
        }
        double ceiling = Math.max(0.0D, Double.isFinite(maxMana) ? maxMana : 0.0D);
        if (caster.level() instanceof net.minecraft.server.level.ServerLevel sl) {
            com.otectus.magicnpcs.core.persistence.FieldRecords records =
                    com.otectus.magicnpcs.core.persistence.FieldRecords.get(sl);
            if (records != null) {
                com.otectus.magicnpcs.core.persistence.FieldRecords.EconomyRecord econ =
                        records.getOrCreateEconomy(caster.getUUID());
                if (econ.initialized() && econ.lastManagedMana() >= 0.0D) {
                    double restored = Math.min(ceiling, econ.lastManagedMana());
                    MagicData.getPlayerMagicData(caster).setMana((float) restored);
                    econ.setLastManagedMana(restored);
                    records.markModified();
                    return;
                }
                MagicData.getPlayerMagicData(caster).setMana((float) ceiling);
                econ.markInitialized(ceiling);
                records.markModified();
                return;
            }
        }
        MagicData.getPlayerMagicData(caster).setMana((float) ceiling);
    }

    /** Fill the mob's mana to its max (called on spawn/join). */
    public static void initMana(LivingEntity caster) {
        AttributeInstance max = caster.getAttribute(AttributeRegistry.MAX_MANA);
        if (max != null) {
            MagicData.getPlayerMagicData(caster).setMana((float) max.getValue());
        }
    }

    /**
     * Clamp a caster's current mana into {@code [0, maxMana]}.
     *
     * <p>Iron's {@code MagicData.setMana} only clamps inside its {@code serverPlayer != null} branch,
     * so for a mob nothing bounds the value at either end. Lowering {@code manaMultiplier}, switching
     * Hard→Easy, or a recruit losing rank therefore left the mob permanently above its new maximum
     * with no path back down — {@link #tickRegen} returns early once mana is at or above max, so it
     * never corrected itself.
     */
    public static void clampMana(LivingEntity caster, double maxMana) {
        MagicData data = MagicData.getPlayerMagicData(caster);
        float current = data.getMana();
        float clamped = (float) Math.max(0.0, Math.min(maxMana, current));
        if (clamped != current) {
            data.setMana(clamped);
        }
    }

    /**
     * One regen step, replicating Iron's player formula
     * ({@code maxMana * manaRegen * 0.01 * regenMultiplier}). Call every
     * {@code MagicManager.MANA_REGEN_TICKS}; foreign mobs get no Iron's regen.
     *
     * @return true if the caster's mana actually increased
     */
    public static boolean tickRegen(LivingEntity caster) {
        AttributeInstance max = caster.getAttribute(AttributeRegistry.MAX_MANA);
        AttributeInstance regen = caster.getAttribute(AttributeRegistry.MANA_REGEN);
        if (max == null || regen == null) {
            return false;
        }
        float maxMana = (float) max.getValue();
        MagicData data = MagicData.getPlayerMagicData(caster);
        float before = data.getMana();
        if (before >= maxMana) {
            return false;
        }
        float multiplier = (float) (double) MagicNpcsConfig.REGEN_MULTIPLIER.get();
        float delta = maxMana * (float) regen.getValue() * 0.01f * multiplier;
        if (delta <= 0.0f) {
            return false;
        }
        float next = Math.min(maxMana, before + delta);
        if (next <= before) {
            return false;
        }
        data.setMana(next);
        return true;
    }
}
