package com.otectus.magicnpcs.compat;

import com.otectus.magicnpcs.client.compat.conversations.ConversationsClientBridge;
import com.otectus.magicnpcs.compat.activities.ActivitiesBridge;
import com.otectus.magicnpcs.compat.crime.CrimeBridge;
import com.otectus.magicnpcs.compat.kingdoms.KingdomsBridge;
import com.otectus.magicnpcs.compat.mobcompat.MobCompatBridge;
import org.junit.jupiter.api.Test;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies every Runecraft companion bridge probe (Mob Compatibility, Crime, Kingdoms, Activities,
 * Conversations) resolves exact bytecode signatures against the current local companion artifacts
 * AND fails closed cleanly when absent (§9 R14, §12 R16, SE-011).
 */
class CompanionBindingProbeTest {

    private static final Path MODS_ROOT = Path.of("/home/otectus/Projects/Mods");

    @Test
    void allProbesFailCleanlyWhenCompanionsAreAbsent() {
        ClassLoader base = CompanionBindingProbeTest.class.getClassLoader();
        assertFalse(MobCompatBridge.Binding.probe(base).operational());
        assertFalse(CrimeBridge.Binding.probe(base).operational());
        assertFalse(KingdomsBridge.Binding.probe(base).operational());
        assertFalse(ActivitiesBridge.Binding.probe(base).operational());
        assertFalse(ConversationsClientBridge.Binding.probe(base).operational());
    }

    @Test
    void mobCompatibilityProbePassesAgainstLatestLocalJar() throws Exception {
        Path jar = findLatestJar("MCAMobCompatibility/neoforge-1.21.1/build/libs", "mcamobcompat-neoforge-", ".jar",
                List.of("-api.jar", "-sources.jar", "-runtime-probe.jar"));
        assertNotNull(jar, "Missing local MCAMobCompatibility jar");
        try (URLClassLoader cl = new URLClassLoader(new URL[]{jar.toUri().toURL()},
                CompanionBindingProbeTest.class.getClassLoader())) {
            MobCompatBridge.Binding b = MobCompatBridge.Binding.probe(cl);
            assertTrue(b.operational(), "MobCompat probe failed on " + jar.getFileName() + ": " + b.failureReason());
        }
    }

    @Test
    void crimeProbePassesAgainstLatestLocalApiJar() throws Exception {
        Path jar = findLatestJar("MCACrime/neoforge-1.21.1/build/libs", "mcacrime-", "-api.jar", List.of());
        assertNotNull(jar, "Missing local MCACrime API jar");
        try (URLClassLoader cl = new URLClassLoader(new URL[]{jar.toUri().toURL()},
                CompanionBindingProbeTest.class.getClassLoader())) {
            CrimeBridge.Binding b = CrimeBridge.Binding.probe(cl);
            assertTrue(b.operational(), "Crime probe failed on " + jar.getFileName() + ": " + b.failureReason());
        }
    }

    @Test
    void kingdomsProbePassesAgainstLatestLocalApiJar() throws Exception {
        Path jar = findLatestJar("MCAKingdoms/neoforge-1.21.1/build/libs", "mcakingdoms-", "-api.jar", List.of());
        assertNotNull(jar, "Missing local MCAKingdoms API jar");
        try (URLClassLoader cl = new URLClassLoader(new URL[]{jar.toUri().toURL()},
                CompanionBindingProbeTest.class.getClassLoader())) {
            KingdomsBridge.Binding b = KingdomsBridge.Binding.probe(cl);
            assertTrue(b.operational(), "Kingdoms probe failed on " + jar.getFileName() + ": " + b.failureReason());
        }
    }

    @Test
    void activitiesProbePassesAndBindsIsEntityInActivityAgainstRealApiJars() throws Throwable {
        Path libs = MODS_ROOT.resolve("MCAActivities/neoforge-1.21.1/build/libs");
        assertTrue(Files.isDirectory(libs), "Missing MCAActivities/neoforge-1.21.1/build/libs");
        List<Path> apiJars;
        try (Stream<Path> s = Files.list(libs)) {
            apiJars = s.filter(p -> {
                        String n = p.getFileName().toString();
                        return n.startsWith("mcaactivities-") && n.endsWith("-api.jar");
                    })
                    .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                    .toList();
        }
        assertFalse(apiJars.isEmpty(), "Expected at least one mcaactivities-*-api.jar in " + libs);
        Path latest = apiJars.get(apiJars.size() - 1);
        for (Path jar : apiJars) {
            try (URLClassLoader cl = new URLClassLoader(new URL[]{jar.toUri().toURL()},
                    CompanionBindingProbeTest.class.getClassLoader())) {
                ActivitiesBridge.Binding b = ActivitiesBridge.Binding.probe(cl);
                assertTrue(b.operational(), "Activities probe failed on " + jar.getFileName() + ": " + b.failureReason());
                if (jar.equals(latest)) {
                    assertNotNull(b.mhIsEntityInActivity(),
                            "SE-011: Activities probe must bind McaActivitiesApi.isEntityInActivity(UUID) on " + jar.getFileName());
                    assertFalse((boolean) b.mhIsEntityInActivity().invoke(UUID.randomUUID()),
                            "isEntityInActivity(randomUUID) should return false without an installed backend");
                }
            }
        }
    }

    @Test
    void conversationsProbePassesAgainstLatestLocalApiJar() throws Exception {
        Path jar = findLatestJar("MCAConversations/neoforge-1.21.1/build/libs", "mcaconversations-neoforge-", "-api.jar", List.of());
        assertNotNull(jar, "Missing local MCAConversations API jar");
        try (URLClassLoader cl = new URLClassLoader(new URL[]{jar.toUri().toURL()},
                CompanionBindingProbeTest.class.getClassLoader())) {
            ConversationsClientBridge.Binding b = ConversationsClientBridge.Binding.probe(cl);
            assertTrue(b.operational(), "Conversations probe failed on " + jar.getFileName() + ": " + b.failureReason());
        }
    }

    private static Path findLatestJar(String relDir, String prefix, String suffix, List<String> excludeSuffixes)
            throws Exception {
        Path dir = MODS_ROOT.resolve(relDir);
        if (!Files.isDirectory(dir)) {
            return null;
        }
        try (Stream<Path> s = Files.list(dir)) {
            return s.filter(Files::isRegularFile)
                    .filter(p -> {
                        String n = p.getFileName().toString();
                        if (!n.startsWith(prefix) || !n.endsWith(suffix)) {
                            return false;
                        }
                        for (String ex : excludeSuffixes) {
                            if (n.endsWith(ex)) {
                                return false;
                            }
                        }
                        return true;
                    })
                    .max(Comparator.comparing(p -> p.getFileName().toString()))
                    .orElse(null);
        }
    }
}
