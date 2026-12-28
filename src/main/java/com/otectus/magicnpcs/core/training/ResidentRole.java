package com.otectus.magicnpcs.core.training;

import com.otectus.magicnpcs.core.caster.CastIntent;
import com.otectus.magicnpcs.core.loadout.LoadoutEntry;
import com.otectus.magicnpcs.core.loadout.LoadoutSourceTier;
import com.otectus.magicnpcs.core.loadout.NativeAttackPolicy;
import com.otectus.magicnpcs.core.loadout.SpellcasterLoadout;
import net.minecraft.resources.ResourceLocation;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Immutable data-driven resident profile loaded from {@code data/<ns>/resident_roles/<path>.json}
 * (§8 R11, §11 R09).
 */
public record ResidentRole(
        ResourceLocation id,
        boolean enabled,
        List<ResourceLocation> professions,
        RoleKind roleKind,
        int priority,
        double chance,
        double maxMana,
        double manaRegen,
        List<ResourceLocation> subjects,
        List<LoadoutEntry> spells
) {
    public enum RoleKind {
        CIVILIAN("civilian"),
        DEFENDER("defender");

        private final String json;
        RoleKind(String json) { this.json = json; }
        public String jsonValue() { return json; }

        public static RoleKind parse(String raw) {
            if (raw == null) return null;
            String n = raw.trim().toLowerCase(Locale.ROOT);
            for (RoleKind k : values()) {
                if (k.json.equals(n)) return k;
            }
            return null;
        }
    }

    public ResidentRole {
        professions = professions == null ? List.of() : List.copyOf(professions);
        subjects = subjects == null ? List.of() : List.copyOf(subjects);
        spells = spells == null ? List.of() : List.copyOf(spells);
    }

    /** Stable loadout source id per §8 R11: {@code magicnpcs:resident/<role>} (or {@code <ns>:resident/<path>}). */
    public ResourceLocation loadoutSourceId() {
        return ResourceLocation.fromNamespaceAndPath(id.getNamespace(), "resident/" + id.getPath());
    }

    /** Convert this role into a concrete {@link SpellcasterLoadout} for {@code entityType}. */
    public SpellcasterLoadout toLoadout(ResourceLocation entityType, ResourceLocation profession) {
        return new SpellcasterLoadout(
                entityType,
                profession,
                maxMana,
                manaRegen,
                spells,
                null,
                null,
                1,
                loadoutSourceId(),
                false,
                enabled,
                LoadoutSourceTier.BUILT_IN,
                null,
                NativeAttackPolicy.YIELD,
                null,
                true
        );
    }

    /** Complete tombstone record for {@code {"format":1,"enabled":false}} (§11 R09). */
    public static ResidentRole tombstone(ResourceLocation id) {
        return new ResidentRole(id, false, List.of(), RoleKind.CIVILIAN, 0, 0.0D, 80.0D, 3.0D, List.of(), List.of());
    }

    /** The six curated MCA resident profiles from §8 R11 (used by datagen and offline defaults). */
    public static Map<ResourceLocation, ResidentRole> builtInDefaults() {
        Map<ResourceLocation, ResidentRole> out = new LinkedHashMap<>();

        // healer · cleric: 50%, 90 mana, regen 3; Heal self <=45% 600t (w2) / Blessing of Life ally <=50% 2-8 600t 8t tell (w2)
        out.put(rl("healer"), new ResidentRole(
                rl("healer"), true, List.of(mc("cleric")), RoleKind.CIVILIAN, 0,
                0.50D, 90.0D, 3.0D,
                List.of(rl("dress_wounds"), rl("second_wind"), rl("helping_hand")),
                List.of(
                        selfTrigger(irons("heal"), 1, 2, 600, LoadoutEntry.ResidentTrigger.WOUNDED_SELF, 0.45D),
                        allyHeal(irons("blessing_of_life"), 1, 2, 2.0D, 8.0D, 0.5D, 8, 600, 0.50D, 8.0D)
                )
        ));

        // herbalist · farmer: 50%, 60 mana, regen 2; Oakskin self after injury <=70% 1800t (w1)
        out.put(rl("herbalist"), new ResidentRole(
                rl("herbalist"), true, List.of(mc("farmer")), RoleKind.CIVILIAN, 0,
                0.50D, 60.0D, 2.0D,
                List.of(rl("dress_wounds"), rl("bark_guard")),
                List.of(
                        selfTrigger(irons("oakskin"), 1, 1, 1800, LoadoutEntry.ResidentTrigger.INJURED_RECENTLY, 0.70D)
                )
        ));

        // scholar · librarian: 0%, teacher even without a school
        out.put(rl("scholar"), new ResidentRole(
                rl("scholar"), true, List.of(mc("librarian")), RoleKind.CIVILIAN, 0,
                0.0D, 80.0D, 3.0D,
                List.of(rl("second_wind"), rl("helping_hand"), rl("clear_shot")),
                List.of()
        ));

        // smith · toolsmith or weaponsmith: 0%, practical instructor (armory adds clear_shot dynamically)
        out.put(rl("smith"), new ResidentRole(
                rl("smith"), true, List.of(mc("toolsmith"), mc("weaponsmith")), RoleKind.CIVILIAN, 0,
                0.0D, 80.0D, 3.0D,
                List.of(rl("put_out_flames"), rl("bark_guard")),
                List.of()
        ));

        // warden · mca:guard: 25%, 80 mana, regen 3; Magic Missile 5-16 100t w3 / Guiding Bolt 6-18 240t w1
        out.put(rl("warden"), new ResidentRole(
                rl("warden"), true, List.of(ResourceLocation.fromNamespaceAndPath("mca", "guard")), RoleKind.DEFENDER, 0,
                0.25D, 80.0D, 3.0D,
                List.of(rl("clear_shot"), rl("mark_threat")),
                List.of(
                        defenderShot(irons("magic_missile"), 1, 3, 5.0D, 16.0D, 1.5D, 12, 100),
                        defenderShot(irons("guiding_bolt"), 1, 1, 6.0D, 18.0D, 1.5D, 12, 240)
                )
        ));

        // sentry · mca:archer: 25%, 70 mana, regen 3; Icicle 5-16 120t w3 / Magic Missile 6-18 120t w1
        out.put(rl("sentry"), new ResidentRole(
                rl("sentry"), true, List.of(ResourceLocation.fromNamespaceAndPath("mca", "archer")), RoleKind.DEFENDER, 0,
                0.25D, 70.0D, 3.0D,
                List.of(rl("clear_shot"), rl("cold_retreat")),
                List.of(
                        defenderShot(irons("icicle"), 1, 3, 5.0D, 16.0D, 1.5D, 12, 120),
                        defenderShot(irons("magic_missile"), 1, 1, 6.0D, 18.0D, 1.5D, 12, 120)
                )
        ));

        return Map.copyOf(out);
    }

    /** Vanilla fletcher extra teacher subjects per §8 R11 (Cover the retreat & Wait for an opening). */
    public static List<ResourceLocation> vanillaFletcherSubjects() {
        return List.of(rl("clear_shot"), rl("cold_retreat"));
    }

    private static LoadoutEntry selfTrigger(ResourceLocation spell, int level, int weight, int cooldown,
                                            LoadoutEntry.ResidentTrigger trigger, double selfThreshold) {
        return new LoadoutEntry(spell, level, weight, 0.0D, 0.0D, 0.0D, LoadoutEntry.Role.SUPPORT,
                null, cooldown, null, null, null, null, null, false, List.of(),
                LoadoutEntry.HandRequirement.EITHER, CastIntent.SELF, null, null, trigger, selfThreshold);
    }

    private static LoadoutEntry allyHeal(ResourceLocation spell, int level, int weight,
                                         double minRange, double maxRange, double safety,
                                         int windup, int cooldown, double recipientHp, double allyRadius) {
        return new LoadoutEntry(spell, level, weight, minRange, maxRange, safety, LoadoutEntry.Role.SUPPORT,
                null, cooldown, null, null, null, windup, null, false, List.of(),
                LoadoutEntry.HandRequirement.EITHER, CastIntent.ALLY, recipientHp, allyRadius,
                LoadoutEntry.ResidentTrigger.ORDINARY, null);
    }

    private static LoadoutEntry defenderShot(ResourceLocation spell, int level, int weight,
                                             double minRange, double maxRange, double safety,
                                             int windup, int cooldown) {
        return new LoadoutEntry(spell, level, weight, minRange, maxRange, safety, LoadoutEntry.Role.ATTACK,
                null, cooldown, null, null, null, windup, null, false, List.of(),
                LoadoutEntry.HandRequirement.EITHER, CastIntent.ATTACK, null, null,
                LoadoutEntry.ResidentTrigger.ORDINARY, null);
    }

    private static ResourceLocation rl(String path) { return ResourceLocation.fromNamespaceAndPath("magicnpcs", path); }
    private static ResourceLocation mc(String path) { return ResourceLocation.fromNamespaceAndPath("minecraft", path); }
    private static ResourceLocation irons(String path) { return ResourceLocation.fromNamespaceAndPath("irons_spellbooks", path); }
}
