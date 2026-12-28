package com.otectus.magicnpcs.core.loadout;

import com.otectus.magicnpcs.core.adapter.NpcAdapter;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * Optional declarative encounter phase on a {@link SpellcasterLoadout} (0.9.4 F-02 / Phase B1).
 *
 * <p>When a loadout omits {@code "phases"} (or leaves it empty), phase selection is completely
 * inactive and every spell behaves identically to legacy unphased loadouts. When phases are
 * declared:
 * <ul>
 *   <li>Phases are evaluated in deterministic precedence order: highest {@link #priority()} first,
 *       breaking ties by declaration order;</li>
 *   <li>A spell entry with {@code phase == null} stays eligible across all phases, while an entry
 *       with {@code phase != null} is eligible only while that phase is active;</li>
 *   <li>{@link #once()} latches a phase once entered for the duration of the encounter (clearing only
 *       if the caster leaves combat and recovers to full health);</li>
 *   <li>{@link #hysteresis()} widens a {@code self_hp_below} exit threshold by {@code +hysteresis}
 *       while the phase is already active, preventing heal oscillation around a boundary;</li>
 *   <li>Phase transitions NEVER reset mana or cooldowns and NEVER interrupt an active cast.</li>
 * </ul>
 */
public record LoadoutPhase(
        String id,
        int priority,
        CastCondition condition,
        boolean once,
        double hysteresis,
        Double cooldownMultiplier,
        Integer globalCastCooldownTicks
) {

    public LoadoutPhase {
        id = id == null ? "" : id.trim();
        if (!Double.isFinite(hysteresis) || hysteresis < 0.0D) {
            hysteresis = 0.0D;
        } else if (hysteresis > 0.5D) {
            hysteresis = 0.5D;
        }
    }

    /** True if this phase's entry condition currently holds for {@code caster}/{@code target}. */
    public boolean matchesEntry(Mob caster, LivingEntity target, NpcAdapter adapter) {
        return condition == null || condition.isEmpty() || condition.evaluate(caster, target, adapter);
    }

    /**
     * True if this phase should remain active given that it was ALREADY active (or latched via
     * {@link #once()}). Applies {@link #hysteresis()} to {@code self_hp_below} so healing slightly
     * above the entry threshold does not thrash back and forth.
     */
    public boolean matchesActive(Mob caster, LivingEntity target, NpcAdapter adapter,
                                 boolean currentlyActive, boolean latched) {
        if (once && latched) {
            return true;
        }
        if (condition == null || condition.isEmpty()) {
            return true;
        }
        if (currentlyActive && hysteresis > 0.0D
                && (condition.selfHpBelow() != null || condition.selfHpAtOrAbove() != null
                        || condition.targetHpBelow() != null || condition.targetHpAtOrAbove() != null)) {
            Double selfBelow = condition.selfHpBelow() == null
                    ? null : Math.min(1.0D, condition.selfHpBelow() + hysteresis);
            Double selfAtOrAbove = condition.selfHpAtOrAbove() == null
                    ? null : Math.max(0.0D, condition.selfHpAtOrAbove() - hysteresis);
            Double targetBelow = condition.targetHpBelow() == null
                    ? null : Math.min(1.0D, condition.targetHpBelow() + hysteresis);
            Double targetAtOrAbove = condition.targetHpAtOrAbove() == null
                    ? null : Math.max(0.0D, condition.targetHpAtOrAbove() - hysteresis);
            CastCondition widened = new CastCondition(
                    selfBelow,
                    selfAtOrAbove,
                    targetBelow,
                    targetAtOrAbove,
                    condition.enemiesWithin(),
                    condition.enemiesRadius(),
                    condition.whenRecentlyHurt(),
                    condition.recentDamageWindow());
            return widened.evaluate(caster, target, adapter);
        }
        return condition.evaluate(caster, target, adapter);
    }

    /**
     * Pure deterministic phase resolver usable in unit tests without a world.
     *
     * @param phases          declared phases in file order
     * @param currentPhaseId  previously active phase id, or {@code null}
     * @param latchedIds      mutable/immutable set of already-latched {@code once} phase ids
     * @param selfHpRatio     caster health ratio in {@code [0, 1]}
     * @param targetHpRatio   target health ratio in {@code [0, 1]}, or {@code -1.0} if no target
     * @param entryPredicate  custom predicate for non-HP terms (e.g. enemies_within / recently hurt)
     * @return winning phase, or {@code null} if no phase currently matches
     */
    public static LoadoutPhase resolvePure(List<LoadoutPhase> phases,
                                           String currentPhaseId,
                                           Set<String> latchedIds,
                                           double selfHpRatio,
                                           double targetHpRatio,
                                           java.util.function.Predicate<LoadoutPhase> entryPredicate) {
        if (phases == null || phases.isEmpty()) {
            return null;
        }
        List<IndexedPhase> ordered = sortPhases(phases, currentPhaseId, latchedIds);

        for (IndexedPhase ip : ordered) {
            LoadoutPhase p = ip.phase();
            boolean isCurrent = p.id().equals(currentPhaseId);
            boolean isLatched = latchedIds != null && latchedIds.contains(p.id());
            if (p.once() && isLatched) {
                return p;
            }
            if (!matchesHpPure(p, isCurrent, selfHpRatio, targetHpRatio)) {
                continue;
            }
            if (entryPredicate != null && !entryPredicate.test(p)) {
                continue;
            }
            return p;
        }
        return null;
    }

    private static boolean matchesHpPure(LoadoutPhase p, boolean isCurrent,
                                         double selfHpRatio, double targetHpRatio) {
        CastCondition c = p.condition();
        if (c == null || c.isEmpty()) {
            return true;
        }
        double hyst = (isCurrent && p.hysteresis() > 0.0D) ? p.hysteresis() : 0.0D;
        if (c.selfHpBelow() != null) {
            double threshold = Math.min(1.0D, c.selfHpBelow() + hyst);
            if (selfHpRatio >= threshold) {
                return false;
            }
        }
        if (c.selfHpAtOrAbove() != null) {
            double floor = Math.max(0.0D, c.selfHpAtOrAbove() - hyst);
            if (selfHpRatio < floor) {
                return false;
            }
        }
        if (c.targetHpBelow() != null) {
            double threshold = Math.min(1.0D, c.targetHpBelow() + hyst);
            if (targetHpRatio < 0.0D || targetHpRatio >= threshold) {
                return false;
            }
        }
        if (c.targetHpAtOrAbove() != null) {
            double floor = Math.max(0.0D, c.targetHpAtOrAbove() - hyst);
            if (targetHpRatio < 0.0D || targetHpRatio < floor) {
                return false;
            }
        }
        return true;
    }

    /** Resolve winning phase for a live {@code Mob}, respecting deterministic priority + declaration order. */
    public static LoadoutPhase resolveLive(List<LoadoutPhase> phases,
                                           String currentPhaseId,
                                           Set<String> latchedIds,
                                           Mob caster,
                                           LivingEntity target,
                                           NpcAdapter adapter) {
        if (phases == null || phases.isEmpty()) {
            return null;
        }
        List<IndexedPhase> ordered = sortPhases(phases, currentPhaseId, latchedIds);

        for (IndexedPhase ip : ordered) {
            LoadoutPhase p = ip.phase();
            boolean isCurrent = p.id().equals(currentPhaseId);
            boolean isLatched = latchedIds != null && latchedIds.contains(p.id());
            if (p.matchesActive(caster, target, adapter, isCurrent, isLatched)) {
                return p;
            }
        }
        return null;
    }

    private static List<IndexedPhase> sortPhases(List<LoadoutPhase> phases,
                                                 String currentPhaseId,
                                                 Set<String> latchedIds) {
        List<IndexedPhase> ordered = new ArrayList<>(phases.size());
        for (int i = 0; i < phases.size(); i++) {
            LoadoutPhase p = phases.get(i);
            boolean isLatched = p.once() && latchedIds != null && latchedIds.contains(p.id());
            boolean isStickyCurrent = p.id().equals(currentPhaseId) && (p.hysteresis() > 0.0D || p.once());
            int stickiness = isLatched ? 2 : (isStickyCurrent ? 1 : 0);
            ordered.add(new IndexedPhase(p, i, stickiness));
        }
        ordered.sort(Comparator.comparingInt((IndexedPhase p) -> p.phase().priority()).reversed()
                .thenComparing(Comparator.comparingInt(IndexedPhase::stickiness).reversed())
                .thenComparingInt(IndexedPhase::index));
        return ordered;
    }

    private record IndexedPhase(LoadoutPhase phase, int index, int stickiness) {}
}
