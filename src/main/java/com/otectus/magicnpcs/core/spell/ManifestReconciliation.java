package com.otectus.magicnpcs.core.spell;

import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The manifest measured against the spells Iron's actually registered.
 *
 * <p>A checked-in table drifts silently: 0.9.0 shipped rows for {@code soulfire_ray} and
 * {@code thunder_step}, which no longer register in 3.16.3, and nothing noticed until an instance run
 * counted 114 claimed rows against 111 live spells. This diff turns the next such drift into one WARN
 * per stale row instead of a number nobody can reconcile.
 *
 * <p>Pure and registry-free so it can be unit-tested; the live registry read lives in
 * {@code integration.irons.ManifestReconciler}.
 */
public final class ManifestReconciliation {

    /** Iron's own placeholder spell, which is not a claim about anything and is never counted. */
    private static final String PLACEHOLDER = "none";

    private ManifestReconciliation() {}

    /**
     * @param unregistered manifest rows with no registered spell — stale claims, sorted
     * @param unlisted     registered spells the manifest never mentions, sorted
     * @param rows         how many manifest rows were compared ({@code none} excluded)
     */
    public record Result(List<String> unregistered, List<String> unlisted, int rows) {

        /** One line for {@code /magicnpcs config} and the audit report header. */
        public String summary() {
            return "manifest: " + rows + " rows, " + unregistered.size() + " unregistered, "
                    + unlisted.size() + " unlisted";
        }
    }

    /** Compare both directions; {@code none} counts on neither side. */
    public static Result diff(Set<String> manifestPaths, Set<String> registeredPaths) {
        List<String> unregistered = new ArrayList<>();
        List<String> unlisted = new ArrayList<>();
        int rows = 0;
        for (String path : manifestPaths) {
            if (PLACEHOLDER.equals(path)) {
                continue;
            }
            rows++;
            if (!registeredPaths.contains(path)) {
                unregistered.add(path);
            }
        }
        for (String path : registeredPaths) {
            if (!PLACEHOLDER.equals(path) && !manifestPaths.contains(path)) {
                unlisted.add(path);
            }
        }
        Collections.sort(unregistered);
        Collections.sort(unlisted);
        return new Result(List.copyOf(unregistered), List.copyOf(unlisted), rows);
    }

    /**
     * Outcome of reconciling datapack {@code data/<ns>/spell_manifests/*.json} entries against the
     * live spell registry. Entries naming absent/unregistered spells stay safely filtered out by
     * runtime lookup and school-pool construction.
     *
     * @param totalEntries    total datapack manifest spell entries examined
     * @param registeredCount how many entries resolve to a registered spell
     * @param absentBySource  absent/unregistered spell IDs grouped by declaring manifest file (sorted)
     * @param absentSpells    all absent/unregistered spell IDs (sorted, deduplicated)
     */
    public record DatapackResult(
            int totalEntries,
            int registeredCount,
            Map<ResourceLocation, List<ResourceLocation>> absentBySource,
            List<ResourceLocation> absentSpells) {

        public boolean hasAbsent() {
            return !absentSpells.isEmpty();
        }

        /** Concise once-per-reload summary for logs and {@code /magicnpcs config}. */
        public String summary() {
            if (totalEntries == 0) {
                return "datapack manifests: 0 entries";
            }
            if (absentSpells.isEmpty()) {
                return "datapack manifests: " + totalEntries + " entries, all registered";
            }
            return "datapack manifests: " + totalEntries + " entries, "
                    + absentSpells.size() + " absent/unregistered (filtered out)";
        }

        /** Concise comma-separated sample of absent spell IDs for single-line reload logging. */
        public String formatAbsentSample(int limit) {
            if (absentSpells.isEmpty()) {
                return "";
            }
            int cap = Math.max(1, limit);
            int shown = Math.min(cap, absentSpells.size());
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < shown; i++) {
                if (i > 0) sb.append(", ");
                sb.append(absentSpells.get(i));
            }
            if (absentSpells.size() > shown) {
                sb.append(" (+").append(absentSpells.size() - shown).append(" more)");
            }
            return sb.toString();
        }
    }

    /**
     * Reconcile merged datapack manifest entries against the full set of registered spell IDs
     * (across all namespaces). Pure and registry-free so it can be unit-tested directly.
     */
    public static DatapackResult diffDatapack(
            Map<ResourceLocation, SpellSupportResolver.ManifestEntry> datapackEntries,
            Set<ResourceLocation> registeredSpells) {
        if (datapackEntries == null || datapackEntries.isEmpty()) {
            return new DatapackResult(0, 0, Map.of(), List.of());
        }
        Set<ResourceLocation> registered = registeredSpells == null ? Set.of() : registeredSpells;
        TreeSet<ResourceLocation> absentAll = new TreeSet<>(ResourceLocation::compareTo);
        TreeMap<ResourceLocation, TreeSet<ResourceLocation>> bySource = new TreeMap<>(ResourceLocation::compareTo);
        ResourceLocation unknownSource = ResourceLocation.fromNamespaceAndPath("magicnpcs", "unknown");

        int total = 0;
        int present = 0;
        for (Map.Entry<ResourceLocation, SpellSupportResolver.ManifestEntry> row : datapackEntries.entrySet()) {
            ResourceLocation spellId = row.getKey();
            if (spellId == null) {
                continue;
            }
            total++;
            if (registered.contains(spellId)) {
                present++;
            } else {
                absentAll.add(spellId);
                SpellSupportResolver.ManifestEntry entry = row.getValue();
                ResourceLocation source = (entry != null && entry.fileId() != null)
                        ? entry.fileId() : unknownSource;
                bySource.computeIfAbsent(source, k -> new TreeSet<>(ResourceLocation::compareTo)).add(spellId);
            }
        }

        Map<ResourceLocation, List<ResourceLocation>> immutableBySource = new LinkedHashMap<>();
        bySource.forEach((src, ids) -> immutableBySource.put(src, List.copyOf(ids)));
        return new DatapackResult(total, present, Collections.unmodifiableMap(immutableBySource),
                List.copyOf(absentAll));
    }
}
