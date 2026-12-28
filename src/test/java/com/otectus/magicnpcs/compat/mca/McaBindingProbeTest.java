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
 * 7.7.6+1.20.1 class, field, enum constant, and non-bridge method against the real cached
 * Modrinth universal jar (§8 R10, §12 R16, SE-007, SE-011).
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
    void probeResolvesEveryMemberAgainstRealMca776Jar() throws Exception {
        Path jar = findCachedMca776Jar().orElse(null);
        assertNotNull(jar, "Expected cached minecraft-comes-alive-reborn-7.7.6+1.20.1.jar in Gradle cache");
        assertTrue(Files.isRegularFile(jar));

        try (URLClassLoader cl = new URLClassLoader(new URL[]{jar.toUri().toURL()},
                McaBindingProbeTest.class.getClassLoader())) {
            McaBinding binding = McaBinding.probe(cl, false);
            assertTrue(binding.operational(),
                    "McaBinding failed against " + jar + ": " + binding.failureReason());
            assertEquals("forge.net.conczin.mca.", binding.resolvedRoot());
            assertNotNull(binding.villagerClass);
            assertNotNull(binding.zombieClass);
            // SE-007: ZombieVillagerEntityMCA is a distinct hostile Enemy subclass, NOT a living VillagerEntityMCA.
            assertNotEquals(binding.villagerClass, binding.zombieClass);
            assertFalse(binding.villagerClass.isAssignableFrom(binding.zombieClass));
            assertTrue(net.minecraft.world.entity.monster.Enemy.class.isAssignableFrom(binding.zombieClass));
            assertTrue(net.minecraft.world.entity.monster.ZombieVillager.class.isAssignableFrom(binding.zombieClass));
            assertFalse(net.minecraft.world.entity.npc.AbstractVillager.class.isAssignableFrom(binding.zombieClass));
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

    private static Optional<Path> findCachedMca776Jar() throws Exception {
        Path cacheRoot = Path.of(System.getProperty("user.home"), ".gradle", "caches", "modules-2", "files-2.1",
                "maven.modrinth", "minecraft-comes-alive-reborn");
        if (Files.isDirectory(cacheRoot)) {
            try (Stream<Path> walk = Files.walk(cacheRoot)) {
                Optional<Path> cached = walk
                        .filter(p -> p.getFileName().toString().equals("minecraft-comes-alive-reborn-7.7.6+1.20.1.jar"))
                        .findFirst();
                if (cached.isPresent()) {
                    return cached;
                }
            }
        }
        return Optional.empty();
    }

    /**
     * MN-AUD-013: if MCA's entity classes load cleanly but a later brain/config member fails to
     * bind, {@link McaBinding} must quarantine mutations ({@code operational() == false}) while
     * retaining {@code villagerClass} and {@code zombieClass} for fail-closed bystander safety.
     */
    @Test
    void quarantinedBindingRetainsEntityClassesForFailClosedSafety() throws Exception {
        Path jar = findCachedMca776Jar().orElse(null);
        assertNotNull(jar, "Expected cached MCA jar in Gradle cache");
        try (URLClassLoader real = new URLClassLoader(new URL[]{jar.toUri().toURL()},
                McaBindingProbeTest.class.getClassLoader())) {
            ClassLoader brokenConfigLoader = new ClassLoader(real) {
                @Override
                protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                    if (name.endsWith(".mca.Config")) {
                        throw new ClassNotFoundException("simulated missing Config for quarantine test");
                    }
                    return super.loadClass(name, resolve);
                }
            };
            McaBinding quarantined = McaBinding.probe(brokenConfigLoader, false);
            assertFalse(quarantined.operational(), "missing mandatory member must mark binding non-operational");
            assertNotNull(quarantined.villagerClass,
                    "quarantined McaBinding must retain VillagerEntityMCA for fail-closed bystander safety");
            assertNotNull(quarantined.zombieClass,
                    "quarantined McaBinding must retain ZombieVillagerEntityMCA for fail-closed hostile exclusion");
        }
    }
}
