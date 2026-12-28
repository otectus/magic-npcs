package com.otectus.magicnpcs.core;

/**
 * A plain, Iron's-free snapshot of one registered Iron's spell, for the
 * {@code /magicnpcs spells} command and the generated id reference. Produced on the
 * integration side ({@code IronsBridge.listSpells}) so the command package never
 * imports Iron's.
 *
 * @param id               full registry id, e.g. {@code irons_spellbooks:magic_missile}
 * @param school           school id path, e.g. {@code fire} (empty if none)
 * @param rarity           rarity name, e.g. {@code COMMON}
 * @param cooldownTicks    Iron's default cooldown at level 1, in ticks (20 = 1 s)
 * @param castType         Iron's cast type, e.g. {@code INSTANT}, {@code LONG}, {@code CONTINUOUS}
 * @param mobFriendly      verified/trusted mob-cast support verdict
 * @param provenance       which layer decided the spell's capability: {@code VERIFIED}, {@code OVERRIDE},
 *                         {@code MANIFEST}, {@code NAMESPACE_TRUSTED} or {@code UNVERIFIED}
 * @param capability       resolved {@code SpellCapability} name, e.g. {@code DIRECT}, {@code TARGET_ENTITY},
 *                         {@code PLAYER_ONLY}, {@code UNVERIFIED}
 * @param filteredByConfig true when {@code spells.spellBlacklist} or {@code spells.spellWhitelist} currently blocks it
 */
public record SpellInfo(
        String id,
        String school,
        String rarity,
        int cooldownTicks,
        String castType,
        boolean mobFriendly,
        String provenance,
        String capability,
        boolean filteredByConfig
) {
    /** Compatibility constructor for callers predating capability/filter diagnostic columns. */
    public SpellInfo(String id, String school, String rarity, int cooldownTicks,
                     String castType, boolean mobFriendly, String provenance) {
        this(id, school, rarity, cooldownTicks, castType, mobFriendly, provenance, "", false);
    }
}
