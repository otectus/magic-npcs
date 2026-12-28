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
 * 7.8.5+1.21.1 class, field, enum constant, and non-bridge method against the real cached
 * NeoForge jar (§8 R10, §12 R16, SE-007, SE-011).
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
    void probeResolvesEveryMemberAgainstRealMcaNeoForgeJar() throws Exception {
        Path jar = findCachedMcaNeoForgeJar().orElse(null);
        assertNotNull(jar, "Expected cached mca-neoforge-7.8.5+1.21.1.jar in Gradle cache");
        assertTrue(Files.isRegularFile(jar));

        try (URLClassLoader cl = new URLClassLoader(new URL[]{jar.toUri().toURL()},
                McaBindingProbeTest.class.getClassLoader())) {
            McaBinding binding = McaBinding.probe(cl, false);
            assertTrue(binding.operational(),
                    "McaBinding failed against " + jar + ": " + binding.failureReason());
            assertTrue("neoforge.net.conczin.mca.".equals(binding.resolvedRoot())
                            || "net.conczin.mca.".equals(binding.resolvedRoot()),
                    "Unexpected MCA root: " + binding.resolvedRoot());
            assertNotNull(binding.villagerClass);
            assertNotNull(binding.zombieClass);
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

    private static Optional<Path> findCachedMcaNeoForgeJar() throws Exception {
        Path[] roots = {
                Path.of(System.getProperty("user.home"), ".gradle", "caches", "modules-2", "files-2.1",
                        "net.conczin.mca", "mca-neoforge"),
                Path.of(System.getProperty("user.home"), ".gradle", "caches", "modules-2", "files-2.1",
                        "maven.modrinth", "minecraft-comes-alive-reborn")
        };
        for (Path cacheRoot : roots) {
            if (!Files.isDirectory(cacheRoot)) {
                continue;
            }
            try (Stream<Path> walk = Files.walk(cacheRoot)) {
                Optional<Path> cached = walk
                        .filter(p -> {
                            String name = p.getFileName().toString();
                            return name.contains("7.8.5+1.21.1") && name.endsWith(".jar");
                        })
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
        Path jar = findCachedMcaNeoForgeJar().orElse(null);
        assertNotNull(jar, "Expected cached MCA NeoForge jar in Gradle cache");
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
