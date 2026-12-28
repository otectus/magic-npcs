package com.otectus.magicnpcs.core.spell;

import com.google.gson.JsonParser;
import com.otectus.magicnpcs.MagicNpcs;
import net.minecraft.resources.ResourceLocation;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Shipped, empirically audited add-on spell capability manifests loaded from
 * {@code /data/magicnpcs/builtin_addon_manifests/*.json} on the mod classpath (Phase C / F-03).
 *
 * <p>Evaluated strictly at Tier 3 (built-in verified table) inside {@link SpellSupportResolver}:
 * <ul>
 *   <li>Tier 1 ({@code spells.capabilityOverrides}) always outranks these rows;</li>
 *   <li>Tier 2 (datapack {@code data/&lt;ns&gt;/spell_manifests/*.json}) always outranks these rows,
 *       regardless of datapack namespace sort order;</li>
 *   <li>Spells NOT listed here return {@code null} (never {@code UNVERIFIED} with {@code VERIFIED}
 *       provenance), so newly added or unproven spells in an add-on namespace still fall cleanly to
 *       Tier 4 ({@code spells.trustedNamespaces}) and Tier 5 ({@code UNVERIFIED});</li>
 *   <li>When an add-on mod is absent, these static lookup rows produce zero errors or reload noise.</li>
 * </ul>
 */
public final class BuiltinAddonManifests {

    private static final String RESOURCE_ROOT = "/data/magicnpcs/builtin_addon_manifests/";

    /** Ordered list of audited add-on manifest JSON files bundled in this jar. */
    private static final List<String> FILES = List.of(
            "aether_spellbooks.json",
            "dacxirons.json",
            "darkdoppelganger.json",
            "dnmmod.json",
            "eclipse_arcana.json",
            "gtbcs_geomancy_plus.json",
            "iss_elden_ring.json",
            "iss_magicfromtheeast.json",
            "somakespells.json",
            "traveloptics.json",
            "wizardshelp.json",
            "xzcnox_spell_extension.json"
    );

    private static volatile Loaded loaded;

    private record Loaded(
            Map<ResourceLocation, SpellSupportResolver.ManifestEntry> entries,
            int fileCount,
            Set<String> namespaces
    ) {}

    private BuiltinAddonManifests() {}

    private static Loaded ensureLoaded() {
        Loaded cur = loaded;
        if (cur != null) {
            return cur;
        }
        synchronized (BuiltinAddonManifests.class) {
            cur = loaded;
            if (cur != null) {
                return cur;
            }
            Map<ResourceLocation, SpellSupportResolver.ManifestEntry> map = new LinkedHashMap<>();
            Set<String> namespaces = new TreeSet<>();
            int filesLoaded = 0;
            for (String file : FILES) {
                String path = RESOURCE_ROOT + file;
                try (InputStream in = BuiltinAddonManifests.class.getResourceAsStream(path)) {
                    if (in == null) {
                        continue;
                    }
                    String stem = file.endsWith(".json") ? file.substring(0, file.length() - 5) : file;
                    ResourceLocation fid = ResourceLocation.fromNamespaceAndPath("magicnpcs", "builtin_addon_manifests/" + stem);
                    var json = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8));
                    SpellManifestJson.Parsed parsed = SpellManifestJson.parse(fid, json);
                    if (!parsed.entries().isEmpty()) {
                        filesLoaded++;
                        for (Map.Entry<ResourceLocation, SpellSupportResolver.ManifestEntry> e : parsed.entries().entrySet()) {
                            map.put(e.getKey(), e.getValue());
                            namespaces.add(e.getKey().getNamespace());
                        }
                    }
                } catch (Exception e) {
                    MagicNpcs.LOGGER.warn("Failed loading built-in add-on spell manifest {}: {}", path, e.toString());
                }
            }
            cur = new Loaded(Collections.unmodifiableMap(map), filesLoaded, Collections.unmodifiableSet(namespaces));
            loaded = cur;
            return cur;
        }
    }

    /**
     * @return verified capability for an audited add-on spell, or {@code null} if this spell is not
     *         covered (allowing Tier 4 namespace trust or Tier 5 UNVERIFIED to decide).
     */
    public static SpellCapability capabilityOf(ResourceLocation spellId) {
        if (spellId == null) {
            return null;
        }
        SpellSupportResolver.ManifestEntry entry = ensureLoaded().entries().get(spellId);
        return entry == null ? null : entry.capability();
    }

    /** @return human-readable {@code verified_against} tag for {@code spellId}, or {@code null}. */
    public static String verifiedAgainst(ResourceLocation spellId) {
        if (spellId == null) {
            return null;
        }
        SpellSupportResolver.ManifestEntry entry = ensureLoaded().entries().get(spellId);
        return entry == null ? null : entry.verifiedAgainst();
    }

    /** @return total verified add-on spell rows shipped in this build. */
    public static int spellCount() {
        return ensureLoaded().entries().size();
    }

    /** @return number of shipped verified add-on manifest files loaded. */
    public static int addonCount() {
        return ensureLoaded().fileCount();
    }

    /** @return sorted set of spell namespaces covered by shipped add-on manifests. */
    public static Set<String> namespaces() {
        return ensureLoaded().namespaces();
    }

    /** @return immutable view of all shipped verified add-on rows (for diagnostics & parity tests). */
    public static Map<ResourceLocation, SpellSupportResolver.ManifestEntry> snapshot() {
        return ensureLoaded().entries();
    }
}
