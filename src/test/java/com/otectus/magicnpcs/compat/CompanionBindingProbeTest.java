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

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies every Runecraft companion bridge probe (Mob Compatibility 0.4.3, Crime 1.0.1,
 * Kingdoms 0.6.0, Activities 0.1.0/0.1.1, Conversations 2.1.0) resolves exact bytecode signatures
 * against the real local companion artifacts AND fails closed cleanly when absent (§9 R14, §12 R16).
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
    void mobCompatibility043ProbePassesAgainstRealJar() throws Exception {
        Path jar = MODS_ROOT.resolve("MCAMobCompatibility/build/libs/mcamobcompat-forge-0.4.3+1.20.1.jar");
        assertTrue(Files.isRegularFile(jar), "Missing local jar: " + jar);
        try (URLClassLoader cl = new URLClassLoader(new URL[]{jar.toUri().toURL()},
                CompanionBindingProbeTest.class.getClassLoader())) {
            MobCompatBridge.Binding b = MobCompatBridge.Binding.probe(cl);
            assertTrue(b.operational(), "MobCompat probe failed: " + b.failureReason());
        }
    }

    @Test
    void crime101ProbePassesAgainstRealApiJar() throws Exception {
        Path jar = MODS_ROOT.resolve("MCACrime/build/libs/mcacrime-1.0.1-api.jar");
        assertTrue(Files.isRegularFile(jar), "Missing local jar: " + jar);
        try (URLClassLoader cl = new URLClassLoader(new URL[]{jar.toUri().toURL()},
                CompanionBindingProbeTest.class.getClassLoader())) {
            CrimeBridge.Binding b = CrimeBridge.Binding.probe(cl);
            assertTrue(b.operational(), "Crime probe failed: " + b.failureReason());
        }
    }

    @Test
    void kingdoms060ProbePassesAgainstRealApiJar() throws Exception {
        Path jar = MODS_ROOT.resolve("MCAKingdoms/build/libs/mcakingdoms-0.6.0-api.jar");
        assertTrue(Files.isRegularFile(jar), "Missing local jar: " + jar);
        try (URLClassLoader cl = new URLClassLoader(new URL[]{jar.toUri().toURL()},
                CompanionBindingProbeTest.class.getClassLoader())) {
            KingdomsBridge.Binding b = KingdomsBridge.Binding.probe(cl);
            assertTrue(b.operational(), "Kingdoms probe failed: " + b.failureReason());
        }
    }

    @Test
    void activities010And011ProbesPassAgainstRealApiJars() throws Exception {
        for (String ver : new String[]{"0.1.0", "0.1.1"}) {
            Path jar = MODS_ROOT.resolve("MCAActivities/build/libs/mcaactivities-" + ver + "-api.jar");
            assertTrue(Files.isRegularFile(jar), "Missing local jar: " + jar);
            try (URLClassLoader cl = new URLClassLoader(new URL[]{jar.toUri().toURL()},
                    CompanionBindingProbeTest.class.getClassLoader())) {
                ActivitiesBridge.Binding b = ActivitiesBridge.Binding.probe(cl);
                assertTrue(b.operational(), "Activities " + ver + " probe failed: " + b.failureReason());
            }
        }
    }

    @Test
    void conversations210ProbePassesAgainstRealApiJar() throws Exception {
        Path jar = MODS_ROOT.resolve("MCAConversations/build/libs/mcaconversations-2.1.0-api.jar");
        assertTrue(Files.isRegularFile(jar), "Missing local jar: " + jar);
        try (URLClassLoader cl = new URLClassLoader(new URL[]{jar.toUri().toURL()},
                CompanionBindingProbeTest.class.getClassLoader())) {
            ConversationsClientBridge.Binding b = ConversationsClientBridge.Binding.probe(cl);
            assertTrue(b.operational(), "Conversations probe failed: " + b.failureReason());
        }
    }
}
