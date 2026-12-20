package com.otectus.magicnpcs.compat.mca;

import org.junit.jupiter.api.Test;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Reflection signature probe verifying {@link McaBinding} resolves every mandatory MCA Reborn
 * 7.7.5+1.20.1 class, field, enum constant, and non-bridge method against the real cached
 * Modrinth universal jar (§8 R10, §12 R16).
 */
class McaBindingProbeTest {

    @Test
    void probeFailsCleanlyWhenMcaIsAbsentFromClassLoader() {
        McaBinding binding = McaBinding.probe(McaBindingProbeTest.class.getClassLoader(), false);
        assertFalse(binding.operational(), "MCA jar should not be on default unit test classpath");
        assertNotNull(binding.failureReason());
        assertFalse(binding.failureReason().isBlank());
    }

    @Test
    void probeResolvesEveryMemberAgainstRealMca775Jar() throws Exception {
        Path jar = findCachedMca775Jar().orElse(null);
        assertNotNull(jar, "Expected cached minecraft-comes-alive-reborn-7.7.5+1.20.1.jar in Gradle cache");
        assertTrue(Files.isRegularFile(jar));

        try (URLClassLoader cl = new URLClassLoader(new URL[]{jar.toUri().toURL()},
                McaBindingProbeTest.class.getClassLoader())) {
            McaBinding binding = McaBinding.probe(cl, false);
            assertTrue(binding.operational(),
                    "McaBinding failed against " + jar + ": " + binding.failureReason());
            assertEquals("forge.net.conczin.mca.", binding.resolvedRoot());
            assertNotNull(binding.villagerClass);
            assertNotNull(binding.zombieClass);
            assertNotNull(binding.mhGetProfessionId);
            assertNotNull(binding.mhIsGuard);
            assertNotNull(binding.mhGetMcaBrain);
            assertNotNull(binding.mhGetVillagerBrain);
            assertNotNull(binding.mhGetResidency);
            assertNotNull(binding.mhGetTraits);
            assertNotNull(binding.mhGetInteractions);
            assertNotNull(binding.mhGetAgeState);
            assertNotNull(binding.mhBrainGetCurrentJob);
            assertNotNull(binding.mhBrainGetMoveState);
            assertNotNull(binding.mhBrainIsPanicking);
            assertNotNull(binding.mhBrainGetMoodValue);
            assertNotNull(binding.mhBrainModifyMoodValue);
            assertNotNull(binding.mhBrainGetPersonalityId);
            assertNotNull(binding.mhBrainGetMemories);
            assertNotNull(binding.mhBrainRewardHearts);
            assertNotNull(binding.mhInteractionsGetPlayer);
            assertNotNull(binding.mhMemoriesGetHearts);
            assertNotNull(binding.mhResidencyGetHomeVillage);
            assertNotNull(binding.mhVillageGetId);
            assertNotNull(binding.mhVillageHasBuilding);
            assertNotNull(binding.mhFamilyTreeGet);
            assertNotNull(binding.mhFamilyTreeGetOrEmpty);
            assertNotNull(binding.mhNodeIsDeceased);
            assertNotNull(binding.mhNodePartner);
            assertNotNull(binding.mhNodeRelState);
            assertNotNull(binding.mhNodeIsParent);
            assertNotNull(binding.mhGuardEnemiesIsGuardEnemy);
            assertNotNull(binding.mhTraitsHasTrait);
            assertNotNull(binding.mhConfigGetInstance);
            assertNotNull(binding.mhConfigHeartsFriend);
        }
    }

    private static Optional<Path> findCachedMca775Jar() throws Exception {
        Path cacheRoot = Path.of(System.getProperty("user.home"), ".gradle", "caches", "modules-2", "files-2.1",
                "maven.modrinth", "minecraft-comes-alive-reborn");
        if (!Files.isDirectory(cacheRoot)) {
            return Optional.empty();
        }
        try (Stream<Path> walk = Files.walk(cacheRoot)) {
            return walk.filter(p -> p.getFileName().toString().equals("minecraft-comes-alive-reborn-7.7.5+1.20.1.jar"))
                    .findFirst();
        }
    }
}
