package com.otectus.magicnpcs.gametest;

import com.otectus.magicnpcs.MagicNpcs;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraftforge.fml.ModList;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Decides whether an integration GameTest may skip, verifies loaded dependency versions against
 * profile expectations (R16 / A19), and records what actually ran.
 *
 * <p>Vanilla + Forge only, and it names no optional mod: the mod ids and expected versions come from
 * the profile properties passed by Gradle.
 */
public final class PositiveProfile {

    /** System property naming the selected profile, or absent for the offline smoke run. */
    public static final String PROFILE_PROPERTY = "magicnpcs.positiveProfile";

    /** System property carrying the comma-separated mod ids the selected profile requires. */
    public static final String REQUIRED_MODS_PROPERTY = "magicnpcs.requiredMods";

    /** System property carrying comma-separated {@code modId=expectedVersion} assertions (A19). */
    public static final String EXPECTED_VERSIONS_PROPERTY = "magicnpcs.expectedVersions";

    /** System property carrying comma-separated mod ids that MUST be absent for this profile. */
    public static final String FORBIDDEN_MODS_PROPERTY = "magicnpcs.forbiddenMods";

    /** System property naming the file the executed/skipped/failed counts are written to. */
    public static final String REPORT_PROPERTY = "magicnpcs.gametestReport";

    /** What a test should do about a host mod it needs. */
    public enum Verdict {
        /** The host is present (and version-valid if pinned): run the positive path. */
        RUN,
        /** The host is absent and no profile requires it: skip, and say so in the counts. */
        SKIP,
        /** The host is absent and the selected profile requires it: fail, naming the mod. */
        MISSING_REQUIRED,
        /** The host is present, but its loaded version disagrees with the profile pin (A19). */
        VERSION_MISMATCH,
        /** A mod explicitly forbidden by this profile (e.g. Iron's in field-only) is loaded. */
        FORBIDDEN_LOADED
    }

    private static final AtomicInteger EXECUTED = new AtomicInteger();
    private static final AtomicInteger SKIPPED = new AtomicInteger();
    private static final AtomicInteger FAILED = new AtomicInteger();

    private static final Set<String> SKIPPED_POSITIVE = Collections.synchronizedSet(new LinkedHashSet<>());
    private static final Set<String> SKIPPED_NOT_IN_PROFILE = Collections.synchronizedSet(new LinkedHashSet<>());
    private static final Set<String> FAILURES = Collections.synchronizedSet(new LinkedHashSet<>());
    private static final Set<String> VERSION_MISMATCHES = Collections.synchronizedSet(new LinkedHashSet<>());
    private static final Set<String> FORBIDDEN_LOADED = Collections.synchronizedSet(new LinkedHashSet<>());
    private static final Map<String, String> OBSERVED_VERSIONS = Collections.synchronizedMap(new LinkedHashMap<>());

    private static volatile boolean reportHookInstalled;

    private PositiveProfile() {}

    /**
     * Pure decision helper for unit tests (backward-compatible 3-arg overload).
     */
    public static Verdict verdictFor(String modId, boolean present, Set<String> requiredMods) {
        return verdictFor(modId, present, null, requiredMods, Map.of(), Set.of());
    }

    /**
     * Full pure decision including loaded-version pin and forbidden-mod checks (A19 / Q01).
     */
    public static Verdict verdictFor(String modId, boolean present, String loadedVersion,
                                     Set<String> requiredMods, Map<String, String> expectedVersions,
                                     Set<String> loadedForbidden) {
        if (loadedForbidden != null && !loadedForbidden.isEmpty()) {
            return Verdict.FORBIDDEN_LOADED;
        }
        if (present) {
            if (expectedVersions != null && modId != null) {
                String expected = expectedVersions.get(modId.toLowerCase(Locale.ROOT));
                if (expected != null && !expected.isBlank() && !expected.equals(loadedVersion)) {
                    return Verdict.VERSION_MISMATCH;
                }
            }
            return Verdict.RUN;
        }
        return requiredMods != null && requiredMods.contains(modId)
                ? Verdict.MISSING_REQUIRED
                : Verdict.SKIP;
    }

    /** Parse {@code modId=version,modId2=version2} into an immutable map. */
    public static Map<String, String> parseExpectedVersions(String raw) {
        if (raw == null || raw.isBlank()) {
            return Map.of();
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (String part : raw.split(",")) {
            int eq = part.indexOf('=');
            if (eq <= 0 || eq == part.length() - 1) {
                continue;
            }
            String id = part.substring(0, eq).trim().toLowerCase(Locale.ROOT);
            String ver = part.substring(eq + 1).trim();
            if (!id.isEmpty() && !ver.isEmpty()) {
                out.put(id, ver);
            }
        }
        return Map.copyOf(out);
    }

    /** @return the profile selected for this run, or {@code null} for the offline smoke run. */
    public static String selected() {
        String profile = System.getProperty(PROFILE_PROPERTY);
        return profile == null || profile.isBlank() ? null : profile.trim();
    }

    /** @return the mod ids the selected profile requires; empty when no profile is selected. */
    public static Set<String> requiredMods() {
        return parseIdSet(System.getProperty(REQUIRED_MODS_PROPERTY));
    }

    /** @return the mod ids that MUST be absent for the selected profile. */
    public static Set<String> forbiddenMods() {
        return parseIdSet(System.getProperty(FORBIDDEN_MODS_PROPERTY));
    }

    /** @return exact expected mod versions for the selected profile. */
    public static Map<String, String> expectedVersions() {
        return parseExpectedVersions(System.getProperty(EXPECTED_VERSIONS_PROPERTY));
    }

    private static Set<String> parseIdSet(String raw) {
        if (raw == null || raw.isBlank()) {
            return Set.of();
        }
        Set<String> mods = new LinkedHashSet<>();
        for (String part : raw.split(",")) {
            String id = part.trim().toLowerCase(Locale.ROOT);
            if (!id.isEmpty()) {
                mods.add(id);
            }
        }
        return Set.copyOf(mods);
    }

    /**
     * Record a standalone positive test (e.g. {@code field-only}) and verify forbidden mods are absent
     * and any pinned versions match.
     */
    public static boolean requireStandalone(GameTestHelper helper, String testName) {
        installReportHook();
        recordObservedRuntime();
        Set<String> badForbidden = loadedForbiddenMods();
        if (!badForbidden.isEmpty()) {
            FAILED.incrementAndGet();
            FORBIDDEN_LOADED.addAll(badForbidden);
            FAILURES.add(testName + " (forbidden mod loaded: " + String.join(",", badForbidden) + ")");
            helper.fail("profile '" + selected() + "' forbids " + badForbidden
                    + " but it is loaded — preflight failure");
            return false;
        }
        EXECUTED.incrementAndGet();
        return true;
    }

    /**
     * Gate one integration test on the host mod it needs, also checking exact version pins when active.
     */
    public static boolean require(GameTestHelper helper, String modId, String testName) {
        installReportHook();
        recordObservedRuntime();
        String key = modId.toLowerCase(Locale.ROOT);
        boolean present = isLoaded(key);
        String loadedVer = loadedVersion(key);
        if (present && loadedVer != null) {
            OBSERVED_VERSIONS.put(key, loadedVer);
        }
        Set<String> badForbidden = loadedForbiddenMods();
        Map<String, String> expected = expectedVersions();
        Verdict verdict = verdictFor(key, present, loadedVer, requiredMods(), expected, badForbidden);
        switch (verdict) {
            case RUN -> {
                EXECUTED.incrementAndGet();
                return true;
            }
            case SKIP -> {
                SKIPPED.incrementAndGet();
                if (selected() != null) {
                    SKIPPED_NOT_IN_PROFILE.add(testName + " (" + key + " absent)");
                }
                helper.succeed();
                return false;
            }
            case FORBIDDEN_LOADED -> {
                FAILED.incrementAndGet();
                FORBIDDEN_LOADED.addAll(badForbidden);
                FAILURES.add(testName + " (forbidden mods loaded: " + String.join(",", badForbidden) + ")");
                helper.fail("profile '" + selected() + "' forbids " + badForbidden + ", which is loaded");
                return false;
            }
            case VERSION_MISMATCH -> {
                String want = expected.get(key);
                String msg = key + " expected=" + want + " actual=" + loadedVer;
                FAILED.incrementAndGet();
                VERSION_MISMATCHES.add(msg);
                FAILURES.add(testName + " (" + msg + ")");
                helper.fail("profile '" + selected() + "' version mismatch: " + msg);
                return false;
            }
            default -> {
                FAILED.incrementAndGet();
                FAILURES.add(testName + " (" + key + " not loaded)");
                SKIPPED_POSITIVE.add(testName + " (" + key + " required but absent)");
                helper.fail("profile '" + selected() + "' requires " + key
                        + ", which is not loaded — this is a preflight failure, not a test result");
                return false;
            }
        }
    }

    public static void missingHostCapability(GameTestHelper helper, String testName, String what) {
        FAILED.incrementAndGet();
        FAILURES.add(testName + " (" + what + ")");
        helper.fail(testName + ": " + what);
    }

    private static Set<String> loadedForbiddenMods() {
        Set<String> forbidden = forbiddenMods();
        if (forbidden.isEmpty()) {
            return Set.of();
        }
        Set<String> found = new LinkedHashSet<>();
        for (String id : forbidden) {
            if (isLoaded(id)) {
                found.add(id + "=" + loadedVersion(id));
            }
        }
        return found;
    }

    private static void recordObservedRuntime() {
        for (String mod : requiredMods()) {
            String ver = loadedVersion(mod);
            if (ver != null) {
                OBSERVED_VERSIONS.put(mod, ver);
            }
        }
        for (String mod : expectedVersions().keySet()) {
            String ver = loadedVersion(mod);
            if (ver != null) {
                OBSERVED_VERSIONS.put(mod, ver);
            }
        }
        String magic = loadedVersion(MagicNpcs.MODID);
        if (magic != null) {
            OBSERVED_VERSIONS.put(MagicNpcs.MODID, magic);
        }
        String forge = loadedVersion("forge");
        if (forge != null) {
            OBSERVED_VERSIONS.put("forge", forge);
        }
    }

    private static boolean isLoaded(String modId) {
        try {
            return ModList.get() != null && ModList.get().isLoaded(modId);
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    private static String loadedVersion(String modId) {
        try {
            if (ModList.get() == null) {
                return null;
            }
            return ModList.get().getModContainerById(modId)
                    .map(c -> c.getModInfo().getVersion().toString())
                    .orElse(null);
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private static synchronized void installReportHook() {
        if (reportHookInstalled) {
            return;
        }
        String path = System.getProperty(REPORT_PROPERTY);
        if (path == null || path.isBlank()) {
            reportHookInstalled = true;
            return;
        }
        reportHookInstalled = true;
        Runtime.getRuntime().addShutdownHook(new Thread(() -> writeReport(Path.of(path)), "magicnpcs-gametest-report"));
    }

    private static void writeReport(Path path) {
        Properties report = new Properties();
        report.setProperty("profile", selected() == null ? "" : selected());
        report.setProperty("requiredMods", String.join(",", requiredMods()));
        report.setProperty("expectedVersions", System.getProperty(EXPECTED_VERSIONS_PROPERTY, ""));
        report.setProperty("forbiddenMods", String.join(",", forbiddenMods()));
        StringBuilder observed = new StringBuilder();
        synchronized (OBSERVED_VERSIONS) {
            boolean first = true;
            for (Map.Entry<String, String> e : OBSERVED_VERSIONS.entrySet()) {
                if (!first) observed.append(", ");
                observed.append(e.getKey()).append('=').append(e.getValue());
                first = false;
            }
        }
        report.setProperty("observedVersions", observed.toString());
        report.setProperty("versionMismatches", String.join("; ", VERSION_MISMATCHES));
        report.setProperty("forbiddenLoaded", String.join("; ", FORBIDDEN_LOADED));
        report.setProperty("executed", Integer.toString(EXECUTED.get()));
        report.setProperty("skipped", Integer.toString(SKIPPED.get()));
        report.setProperty("failed", Integer.toString(FAILED.get()));
        report.setProperty("skippedPositive", String.join("; ", SKIPPED_POSITIVE));
        report.setProperty("skippedNotInProfile", String.join("; ", SKIPPED_NOT_IN_PROFILE));
        report.setProperty("failures", String.join("; ", FAILURES));
        try {
            Files.createDirectories(path.getParent());
            try (OutputStream out = Files.newOutputStream(path)) {
                report.store(out, "magicnpcs positive integration profile result");
            }
        } catch (IOException e) {
            MagicNpcs.LOGGER.error("Could not write the positive-profile GameTest report to {}", path, e);
        }
    }
}
