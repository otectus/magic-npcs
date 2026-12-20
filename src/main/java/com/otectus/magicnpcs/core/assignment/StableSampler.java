package com.otectus.magicnpcs.core.assignment;

import com.otectus.magicnpcs.core.loadout.LoadoutEntry;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Deterministic private-RNG sampling for generated magic schools and role eligibility (R02, A03).
 *
 * <p>Never consumes {@code mob.getRandom()}. Uses a persisted per-actor {@code long} seed mixed with
 * stable Java string hashes of school id, profession id, and purpose so reloads, previews, promotions,
 * and weight edits never churn an actor's live spell set.
 */
public final class StableSampler {

    /** Fixed domain constant specified in §7 R02 ("MN092"). */
    public static final long DOMAIN_CONSTANT = 0x4D4E303932L;

    public static final String PURPOSE_ELIGIBILITY = "eligibility";
    public static final String PURPOSE_SELECTION = "selection";
    public static final String PURPOSE_SUPPORT_REPLACEMENT = "support_replacement";
    public static final String PURPOSE_REROLL = "reroll";
    public static final String PURPOSE_ROLE_ELIGIBILITY = "role_eligibility";

    private StableSampler() {}

    /**
     * One filtered candidate spell ready for deterministic selection.
     *
     * @param canonicalId canonical registry id (used for canonical sorting and dedup)
     * @param level       resolved legal spell level
     * @param weight      positive selection weight
     * @param role        ATTACK or SUPPORT
     * @param usableSupport true when this candidate is a safe, usable support spell for non-attackers
     */
    public record Candidate(
            ResourceLocation canonicalId,
            int level,
            int weight,
            LoadoutEntry.Role role,
            boolean usableSupport,
            String rarity
    ) {}

    /**
     * Result of stable sampling: {@code basePicks} are persisted across reloads, while
     * {@code effectivePicks} includes any optional active-lesson substitution without mutating base picks.
     */
    public record SampleResult(List<Candidate> basePicks, List<Candidate> effectivePicks) {}

    /**
     * Derive an actor's initial persisted seed once from UUID halves XOR world seed XOR domain constant (§7 R02).
     */
    public static long initialActorSeed(UUID actorUuid, long worldSeed) {
        long most = actorUuid == null ? 0L : actorUuid.getMostSignificantBits();
        long least = actorUuid == null ? 0L : actorUuid.getLeastSignificantBits();
        return splitMix64(most ^ least ^ worldSeed ^ DOMAIN_CONSTANT);
    }

    /**
     * Derive a purpose-scoped private seed using stable Java string hashes of school, profession, and purpose.
     */
    public static long deriveSeed(long actorSeed, ResourceLocation schoolId,
                                  ResourceLocation professionId, String purpose) {
        long h = actorSeed ^ DOMAIN_CONSTANT;
        h = splitMix64(h ^ ((long) (schoolId == null ? 0 : schoolId.toString().hashCode()) << 32));
        h = splitMix64(h ^ (professionId == null ? 0L : professionId.toString().hashCode()));
        h = splitMix64(h ^ ((long) (purpose == null ? 0 : purpose.hashCode()) * 0x9E3779B97F4A7C15L));
        return h;
    }

    /**
     * Rotate an actor's seed strictly for an authorized explicit reroll (after commit).
     */
    public static long rotateForReroll(long currentSeed, int rerollCount) {
        return splitMix64(currentSeed ^ ((long) (rerollCount + 1) * 0xBF58476D1CE4E5B9L) ^ PURPOSE_REROLL.hashCode());
    }

    /**
     * One deterministic uniform double in [0, 1) for role or school eligibility (§7 R02, §8 R11).
     */
    public static double uniformDraw(long actorSeed, ResourceLocation scopeId,
                                     ResourceLocation professionId, String purpose) {
        return RandomSource.create(deriveSeed(actorSeed, scopeId, professionId, purpose)).nextDouble();
    }

    /**
     * Pick one element from a sorted list deterministically using the private sampler.
     */
    public static <T> T pickOne(List<T> items, long actorSeed, ResourceLocation scopeId,
                                ResourceLocation professionId, String purpose) {
        if (items == null || items.isEmpty()) {
            return null;
        }
        RandomSource rng = RandomSource.create(deriveSeed(actorSeed, scopeId, professionId, purpose));
        return items.get(rng.nextInt(items.size()));
    }

    /**
     * Select up to {@code wantCount} distinct candidates deterministically (§7 R02):
     * <ol>
     *   <li>Sort filtered candidates by canonical id and deduplicate first;</li>
     *   <li>Retain still-eligible {@code previousPicks} in their saved order (so changing weights alone
     *       preserves saved picks and only affects future draws);</li>
     *   <li>Refill vacancies using weighted sampling without replacement from the private RNG;</li>
     *   <li>If {@code needsSupport} and no usable support was drawn, swap in one deterministically;</li>
     *   <li>Keep base picks separate from any {@code lessonSpellId} substitution (which may occupy the
     *       last slot when present in the filtered same-school pool without displacing the sole usable
     *       support of a non-attacker).</li>
     * </ol>
     */
    public static SampleResult sample(List<Candidate> rawCandidates,
                                      int wantCount,
                                      List<ResourceLocation> previousPicks,
                                      long actorSeed,
                                      ResourceLocation schoolId,
                                      ResourceLocation professionId,
                                      boolean needsSupport,
                                      ResourceLocation lessonSpellId) {
        if (rawCandidates == null || rawCandidates.isEmpty() || wantCount <= 0) {
            return new SampleResult(List.of(), List.of());
        }
        // 1. Canonical sort + deduplicate by canonicalId.
        List<Candidate> sorted = new ArrayList<>(rawCandidates);
        sorted.sort(Comparator.comparing(c -> c.canonicalId().toString()));
        Map<ResourceLocation, Candidate> byId = new LinkedHashMap<>();
        for (Candidate c : sorted) {
            byId.putIfAbsent(c.canonicalId(), c);
        }
        List<Candidate> pool = new ArrayList<>(byId.values());
        int targetCount = Math.min(wantCount, pool.size());

        // 2. Keep still-eligible previous picks in saved order.
        List<Candidate> base = new ArrayList<>(targetCount);
        Set<ResourceLocation> pickedIds = new LinkedHashSet<>();
        if (previousPicks != null) {
            for (ResourceLocation prev : previousPicks) {
                if (base.size() >= targetCount) {
                    break;
                }
                Candidate match = byId.get(prev);
                if (match != null && pickedIds.add(match.canonicalId())) {
                    base.add(match);
                }
            }
        }

        // 3. Refill vacancies via weighted sampling without replacement from private RNG.
        if (base.size() < targetCount) {
            List<Candidate> remaining = new ArrayList<>();
            for (Candidate c : pool) {
                if (!pickedIds.contains(c.canonicalId())) {
                    remaining.add(c);
                }
            }
            RandomSource rng = RandomSource.create(
                    deriveSeed(actorSeed, schoolId, professionId, PURPOSE_SELECTION));
            while (base.size() < targetCount && !remaining.isEmpty()) {
                Candidate next = removeWeighted(remaining, rng);
                base.add(next);
                pickedIds.add(next.canonicalId());
            }
        }

        // 4. Ensure a usable support slot for non-attackers.
        if (needsSupport && base.stream().noneMatch(Candidate::usableSupport)) {
            List<Candidate> supports = new ArrayList<>();
            for (Candidate c : pool) {
                if (c.usableSupport()) {
                    supports.add(c);
                }
            }
            if (!supports.isEmpty()) {
                RandomSource supportRng = RandomSource.create(
                        deriveSeed(actorSeed, schoolId, professionId, PURPOSE_SUPPORT_REPLACEMENT));
                Candidate supportPick = supports.get(supportRng.nextInt(supports.size()));
                if (base.isEmpty()) {
                    base.add(supportPick);
                } else {
                    base.set(base.size() - 1, supportPick);
                }
            }
        }

        // 5. Apply optional lesson substitution onto effectivePicks only (keeping base picks separate).
        List<Candidate> effective = new ArrayList<>(base);
        if (lessonSpellId != null && effective.stream().noneMatch(c -> lessonSpellId.equals(c.canonicalId()))) {
            Candidate lessonCandidate = byId.get(lessonSpellId);
            if (lessonCandidate != null && !effective.isEmpty()) {
                // Find a slot to replace without displacing the sole usable support of a non-attacker.
                long supportCount = effective.stream().filter(Candidate::usableSupport).count();
                int replaceIdx = -1;
                for (int i = effective.size() - 1; i >= 0; i--) {
                    Candidate existing = effective.get(i);
                    if (needsSupport && existing.usableSupport() && supportCount <= 1 && !lessonCandidate.usableSupport()) {
                        continue; // never displace sole usable support of a civilian
                    }
                    replaceIdx = i;
                    break;
                }
                if (replaceIdx >= 0) {
                    effective.set(replaceIdx, lessonCandidate);
                }
            }
        }

        return new SampleResult(List.copyOf(base), List.copyOf(effective));
    }

    private static Candidate removeWeighted(List<Candidate> remaining, RandomSource rng) {
        long total = 0L;
        for (Candidate c : remaining) {
            long w = Math.max(1L, c.weight());
            long sum = total + w;
            total = ((total ^ sum) & (w ^ sum)) < 0 ? Long.MAX_VALUE : sum;
        }
        long roll = Math.floorMod(rng.nextLong(), Math.max(1L, total));
        for (int i = 0; i < remaining.size(); i++) {
            roll -= Math.max(1L, remaining.get(i).weight());
            if (roll < 0) {
                return remaining.remove(i);
            }
        }
        return remaining.remove(remaining.size() - 1);
    }

    private static long splitMix64(long z) {
        z += 0x9E3779B97F4A7C15L;
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }
}
