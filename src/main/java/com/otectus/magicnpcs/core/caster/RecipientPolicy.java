package com.otectus.magicnpcs.core.caster;

import com.otectus.magicnpcs.core.loadout.LoadoutEntry;
import net.minecraft.resources.ResourceLocation;

import java.util.Map;

/**
 * Reviewed support-spell recipient policy table covering all 18 configured Iron's support IDs
 * (R05, A06, A12).
 *
 * <p>Cast-data capability ({@code SpellCapability}) and intended benefit ({@link CastIntent}) are
 * strictly separated: a spell that uses {@code TARGET_ENTITY} may be ally-only ({@code blessing_of_life})
 * or offensive, while {@code heal} is strictly native self-only.
 */
public final class RecipientPolicy {

    /** Classification of a reviewed support spell's safe recipient contract. */
    public enum Classification {
        /** Native self-only heal/buff. */
        NATIVE_SELF,
        /** Single-ally target-entity heal/buff (must bind exact verified ally). */
        ALLY_ENTITY,
        /** Default self-only; explicit authored ally allowed ONLY with positive target match (no self fallback). */
        SELF_OR_EXPLICIT_ALLY,
        /** Ally-centered area field; requires injured ally, exact entity-bound center, and clear area. */
        ALLY_AREA_FIELD,
        /** Self-centered area field; requires verified geometry with no conflicting occupants at launch. */
        SELF_AREA_FIELD,
        /** Placement, damage, targeting, or movement hazard — excluded from generated passive support & lessons. */
        HAZARD_EXCLUDED,
        /** Not in the reviewed table; requires an explicit authored recipient for support usage. */
        UNREVIEWED
    }

    /** Policy entry for one canonical Iron's support spell. */
    public record Rule(
            Classification classification,
            CastIntent defaultSupportIntent,
            boolean allowedInGeneratedSupport,
            boolean allowsExplicitAlly,
            double conservativeAreaRadius,
            String note
    ) {}

    private static final String IRONS = "irons_spellbooks";

    private static final Map<ResourceLocation, Rule> TABLE = buildTable();

    private RecipientPolicy() {}

    private static Map<ResourceLocation, Rule> buildTable() {
        Map<ResourceLocation, Rule> m = new java.util.LinkedHashMap<>();
        // 8 Native self-only spells (§7 R05).
        for (String path : new String[]{
                "heal", "greater_heal", "oakskin", "evasion",
                "invisibility", "spider_aspect", "angel_wing", "heartstop"}) {
            m.put(ResourceLocation.fromNamespaceAndPath(IRONS, path), new Rule(
                    Classification.NATIVE_SELF, CastIntent.SELF, true, false, 0.0D,
                    "native self-only support"));
        }
        // Ally-only target-entity heal (§7 R05).
        m.put(ResourceLocation.fromNamespaceAndPath(IRONS, "blessing_of_life"), new Rule(
                Classification.ALLY_ENTITY, CastIntent.ALLY, true, true, 0.0D,
                "verified single-ally entity-bound heal"));
        // Default self, optional explicit authored ally (§7 R05).
        m.put(ResourceLocation.fromNamespaceAndPath(IRONS, "haste"), new Rule(
                Classification.SELF_OR_EXPLICIT_ALLY, CastIntent.SELF, true, true, 0.0D,
                "default self; explicit authored ally requires verified target match (no self fallback)"));
        // Ally-centered field (§7 R05).
        m.put(ResourceLocation.fromNamespaceAndPath(IRONS, "healing_circle"), new Rule(
                Classification.ALLY_AREA_FIELD, CastIntent.ALLY, false, true, 4.0D,
                "ally-centered verified field with conservative area clearance"));
        // 3 Self-centered area buffs (§7 R05).
        for (String path : new String[]{"cleanse", "fortify", "cloud_of_regeneration"}) {
            m.put(ResourceLocation.fromNamespaceAndPath(IRONS, path), new Rule(
                    Classification.SELF_AREA_FIELD, CastIntent.SELF_AREA, false, false, 6.0D,
                    "self-centered area requiring no conflicting occupants at launch"));
        }
        // 4 Placement/damage/targeting/movement hazards (§7 R05).
        for (String path : new String[]{"shield", "fang_ward", "ice_block", "frost_step"}) {
            m.put(ResourceLocation.fromNamespaceAndPath(IRONS, path), new Rule(
                    Classification.HAZARD_EXCLUDED, null, false, false, 0.0D,
                    "excluded from generated passive support and lessons due to placement/damage/movement hazard"));
        }
        return Map.copyOf(m);
    }

    /** Look up the reviewed rule for a canonical spell id, or an {@code UNREVIEWED} rule if absent. */
    public static Rule ruleFor(ResourceLocation canonicalSpellId) {
        if (canonicalSpellId == null) {
            return UNREVIEWED_RULE;
        }
        return TABLE.getOrDefault(canonicalSpellId, UNREVIEWED_RULE);
    }

    private static final Rule UNREVIEWED_RULE = new Rule(
            Classification.UNREVIEWED, null, false, false, 0.0D,
            "not in reviewed support recipient table; explicit authored recipient required");

    /** All 18 reviewed support spell ids in declaration order (for tests & diagnostics). */
    public static Map<ResourceLocation, Rule> reviewedTable() {
        return TABLE;
    }

    /**
     * Resolve the effective {@link CastIntent} for a loadout entry (or null if unsafe/incompatible).
     *
     * <p>Follows §7 R05 strictly:
     * <ul>
     *   <li>ATTACK entries always resolve to {@link CastIntent#ATTACK};</li>
     *   <li>SUPPORT entries missing {@code recipient} derive their safe mode from the reviewed table
     *       (hazards and unreviewed IDs return null — never silently turned into an attack!);</li>
     *   <li>SUPPORT entries with an explicit {@code recipient} are validated against the reviewed rule.</li>
     * </ul>
     */
    public static CastIntent resolveIntent(ResourceLocation canonicalSpellId, LoadoutEntry.Role role,
                                           CastIntent authoredRecipient) {
        if (role == LoadoutEntry.Role.ATTACK) {
            return (authoredRecipient == null || authoredRecipient == CastIntent.ATTACK)
                    ? CastIntent.ATTACK : null;
        }
        Rule rule = ruleFor(canonicalSpellId);
        if (authoredRecipient == null) {
            return rule.defaultSupportIntent();
        }
        if (authoredRecipient == CastIntent.ATTACK) {
            return null; // support role can never target an enemy
        }
        return switch (rule.classification()) {
            case NATIVE_SELF -> authoredRecipient == CastIntent.SELF ? CastIntent.SELF : null;
            case ALLY_ENTITY -> authoredRecipient == CastIntent.ALLY ? CastIntent.ALLY : null;
            case SELF_OR_EXPLICIT_ALLY -> (authoredRecipient == CastIntent.SELF || authoredRecipient == CastIntent.ALLY)
                    ? authoredRecipient : null;
            case ALLY_AREA_FIELD -> authoredRecipient == CastIntent.ALLY ? CastIntent.ALLY : null;
            case SELF_AREA_FIELD -> authoredRecipient == CastIntent.SELF_AREA ? CastIntent.SELF_AREA : null;
            case HAZARD_EXCLUDED -> null; // excluded from passive support unless explicitly verified elsewhere
            case UNREVIEWED -> authoredRecipient; // explicitly authored recipient on third-party/add-on spell
        };
    }

    /** True when a spell id is safe to include as a generated passive school support slot. */
    public static boolean allowedInGeneratedSupport(ResourceLocation canonicalSpellId) {
        return ruleFor(canonicalSpellId).allowedInGeneratedSupport();
    }

    /** True when the spell is explicitly excluded from generated passive support & teaching. */
    public static boolean isHazardExcluded(ResourceLocation canonicalSpellId) {
        return ruleFor(canonicalSpellId).classification() == Classification.HAZARD_EXCLUDED;
    }

    /** True when this canonical spell requires verifying an ally entity binding (not self). */
    public static boolean isAllyEntityHeal(ResourceLocation canonicalSpellId) {
        return ruleFor(canonicalSpellId).classification() == Classification.ALLY_ENTITY;
    }

    /** Choose the recipient claim family (HEAL vs BUFF) for an active ALLY cast lease (§7 R05). */
    public static ActionLease.EffectFamily effectFamilyFor(ResourceLocation canonicalSpellId, CastIntent intent) {
        if (intent != CastIntent.ALLY) {
            return null;
        }
        Rule rule = ruleFor(canonicalSpellId);
        return rule.classification() == Classification.SELF_OR_EXPLICIT_ALLY
                ? ActionLease.EffectFamily.BUFF
                : ActionLease.EffectFamily.HEAL;
    }
}
