package com.otectus.magicnpcs.integration.irons;

import com.otectus.magicnpcs.MagicNpcs;
import com.otectus.magicnpcs.core.spell.ManifestReconciliation;
import com.otectus.magicnpcs.core.spell.SpellManifestStore;
import io.redspace.ironsspellbooks.api.registry.SpellRegistry;
import io.redspace.ironsspellbooks.api.spells.AbstractSpell;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.fml.ModList;

import java.util.HashSet;
import java.util.Optional;
import java.util.Set;

/**
 * Runs {@link ManifestReconciliation} against the live Iron's registry for both:
 * <ul>
 *   <li>the checked-in {@link SpellManifest} table (once per server start), and</li>
 *   <li>datapack {@code data/<ns>/spell_manifests/*.json} entries in {@link SpellManifestStore}
 *       (once on startup and once per datapack {@code /reload}).</li>
 * </ul>
 *
 * <p>Absent/unregistered datapack spell IDs are summarized once per reload and remain safely
 * filtered out at runtime. Datapack reloads also invalidate cached spell pools, path indexes,
 * and resolved plans so removed or changed manifests take effect immediately.
 */
public final class ManifestReconciler {

    private static final int LOG_SAMPLE_LIMIT = 10;

    private static ManifestReconciliation.Result cached;
    private static ManifestReconciliation.DatapackResult cachedDatapack;
    private static long reconciledDatapackGeneration = -1L;

    private ManifestReconciler() {}

    /**
     * Reconcile the built-in manifest (once per server run) and the current datapack manifests
     * (once per reload generation) against the live spell registry.
     *
     * @return the diff for the built-in {@code irons_spellbooks} namespace
     */
    public static synchronized ManifestReconciliation.Result runOnce() {
        if (cached == null) {
            Set<String> registered = new HashSet<>();
            for (AbstractSpell spell : SpellRegistry.REGISTRY.get()) {
                if (spell == null) {
                    continue;
                }
                ResourceLocation id = spell.getSpellResource();
                if (id != null && "irons_spellbooks".equals(id.getNamespace())) {
                    registered.add(id.getPath());
                }
            }
            ManifestReconciliation.Result result =
                    ManifestReconciliation.diff(SpellManifest.paths(), registered);
            String version = ModList.get().getModContainerById("irons_spellbooks")
                    .map(c -> c.getModInfo().getVersion().toString())
                    .orElse("absent");
            for (String path : result.unregistered()) {
                MagicNpcs.LOGGER.warn("[manifest] manifest row '{}' has no registered spell in Iron's {}; "
                        + "remove it or bump VERIFIED_AGAINST", path, version);
            }
            for (String path : result.unlisted()) {
                MagicNpcs.LOGGER.info("[manifest] Iron's spell '{}' has no manifest row; it is unverified "
                        + "until one is added", path);
            }
            MagicNpcs.LOGGER.info("[manifest] {} (verified against {})", result.summary(),
                    SpellManifest.VERIFIED_AGAINST);
            cached = result;
        }
        reconcileDatapackManifests();
        return cached;
    }

    /**
     * Reconcile the current datapack {@code spell_manifests/*.json} entries against the full
     * {@link SpellRegistry} once per {@link SpellManifestStore#generation()}.
     *
     * @return the datapack reconciliation outcome for the active reload generation
     */
    public static synchronized ManifestReconciliation.DatapackResult reconcileDatapackManifests() {
        long generation = SpellManifestStore.generation();
        if (cachedDatapack != null && reconciledDatapackGeneration == generation) {
            return cachedDatapack;
        }
        Set<ResourceLocation> allRegistered = collectAllRegisteredSpellIds();
        ManifestReconciliation.DatapackResult result =
                ManifestReconciliation.diffDatapack(SpellManifestStore.snapshot(), allRegistered);

        if (result.hasAbsent()) {
            MagicNpcs.LOGGER.warn("[manifest] {} across {} file(s): [{}]",
                    result.summary(),
                    result.absentBySource().size(),
                    result.formatAbsentSample(LOG_SAMPLE_LIMIT));
        } else if (result.totalEntries() > 0) {
            MagicNpcs.LOGGER.info("[manifest] {}", result.summary());
        }

        cachedDatapack = result;
        reconciledDatapackGeneration = generation;
        return result;
    }

    /**
     * Invalidate all cached spell pools, registry path indexes, and resolved plans on datapack
     * reload, and reconcile the newly loaded datapack manifests once against {@link SpellRegistry}.
     */
    public static synchronized void onDatapackReload() {
        invalidateReloadCaches();
        if (SpellRegistry.REGISTRY.get() != null) {
            reconcileDatapackManifests();
        }
    }

    /**
     * Drop cached datapack reconciliation state plus downstream Iron's spell pools, path index,
     * and resolved plan caches so removed/changed manifests take effect immediately.
     */
    public static synchronized void invalidateReloadCaches() {
        cachedDatapack = null;
        reconciledDatapackGeneration = -1L;
        IronsBridge.invalidateCaches();
        SchoolSpellPool.invalidateCaches();
        ResolvedPlanFactory.invalidateCaches();
    }

    private static Set<ResourceLocation> collectAllRegisteredSpellIds() {
        Set<ResourceLocation> registered = new HashSet<>();
        if (SpellRegistry.REGISTRY.get() == null) {
            return registered;
        }
        AbstractSpell none = SpellRegistry.none();
        for (AbstractSpell spell : SpellRegistry.REGISTRY.get()) {
            if (spell == null || spell == none) {
                continue;
            }
            ResourceLocation id = spell.getSpellResource();
            if (id != null) {
                registered.add(id);
            }
        }
        return registered;
    }

    /** @return the reconciliation of this server run, if it has happened yet. */
    public static synchronized Optional<ManifestReconciliation.Result> current() {
        return Optional.ofNullable(cached);
    }

    /** @return the latest datapack manifest reconciliation, if it has run for the current reload. */
    public static synchronized Optional<ManifestReconciliation.DatapackResult> datapackCurrent() {
        return Optional.ofNullable(cachedDatapack);
    }

    /** @return {@link ManifestReconciliation.Result#summary()}, or why there is not one yet. */
    public static synchronized String summary() {
        return cached == null ? "manifest: not yet reconciled" : cached.summary();
    }

    /** @return {@link ManifestReconciliation.DatapackResult#summary()}, or why there is not one yet. */
    public static synchronized String datapackSummary() {
        return cachedDatapack == null ? "datapack manifests: not yet reconciled" : cachedDatapack.summary();
    }

    /** Drop all cached reconciliation results so the next run reads the registry again. */
    public static synchronized void reset() {
        cached = null;
        cachedDatapack = null;
        reconciledDatapackGeneration = -1L;
    }
}
