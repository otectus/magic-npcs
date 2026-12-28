package com.otectus.magicnpcs.core.persistence;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for R08 / A10 / Q15 / Q22: round-trip persistence of player knowledge, social reward
 * caps, actor seeds/supplies/locks, durable economy cooldowns, saturation cap, future-schema
 * read-only mode, corrupt-record quarantine, and dead-actor compaction.
 */
class FieldRecordsTest {

    private static final ResourceLocation DRESS = ResourceLocation.fromNamespaceAndPath("magicnpcs", "dress_wounds");
    private static final ResourceLocation HEAL = ResourceLocation.fromNamespaceAndPath("irons_spellbooks", "heal");
    private static final ResourceLocation HOLY = ResourceLocation.fromNamespaceAndPath("irons_spellbooks", "holy");

    @Test
    void roundTripPreservesPlayerActorAndEconomyState() {
        FieldRecords records = new FieldRecords();
        UUID playerId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();
        UUID teacherId = UUID.randomUUID();

        FieldRecords.PlayerRecord pr = records.getOrCreatePlayer(playerId);
        pr.addLearned(DRESS);
        pr.setAcceptHelp(true);
        assertTrue(pr.canReceiveSocialHeartAward(teacherId, "second_wind", 1000L));
        pr.markSocialHeartReceipt(teacherId, "second_wind", 1000L);
        assertFalse(pr.canReceiveSocialHeartAward(teacherId, "second_wind", 1001L));

        FieldRecords.ActorRecord ar = records.getOrCreateActor(actorId, "mca", 999L, 1000L);
        ar.setSampledPicks(HOLY, List.of(HEAL));
        ar.equipLesson(DRESS, playerId);
        ar.markDemonstrated();
        ar.setWrapUses(5);
        ar.recordEdit(playerId, 1000L, 1200L, true);

        FieldRecords.EconomyRecord er = records.getOrCreateEconomy(actorId);
        er.markInitialized(42.5D);
        assertTrue(er.startSpellCooldown(HEAL, 1000L, 600L));
        er.startActionCooldown("dress_wounds", 1000L, 600L);
        er.startGuardRecovery(1000L, 100L);
        er.startRecipientCareCooldown(1000L, 200L);

        CompoundTag saved = records.save(new CompoundTag());
        FieldRecords loaded = FieldRecords.load(saved);

        assertFalse(loaded.isReadOnly());
        FieldRecords.PlayerRecord lpr = loaded.peekPlayer(playerId);
        assertNotNull(lpr);
        assertTrue(lpr.knows(DRESS));
        assertTrue(lpr.acceptHelp());
        assertTrue(lpr.hasCreditedAction("second_wind"));

        FieldRecords.ActorRecord lar = loaded.peekActor(actorId);
        assertNotNull(lar);
        assertEquals("mca", lar.domain());
        assertEquals(ar.seed(), lar.seed());
        assertEquals(List.of(HEAL), lar.sampledPicks(HOLY));
        assertEquals(DRESS, lar.equippedLesson());
        assertTrue(lar.demonstrated());
        assertEquals(5, lar.wrapUses());
        assertEquals(playerId, lar.changeLockOwner());

        FieldRecords.EconomyRecord ler = loaded.peekEconomy(actorId);
        assertNotNull(ler);
        assertTrue(ler.initialized());
        assertEquals(42.5D, ler.lastManagedMana(), 1e-6);
        assertEquals(500L, ler.spellCooldownRemaining(HEAL, 1100L));
        assertEquals(0L, ler.spellCooldownRemaining(HEAL, 1600L));
        assertEquals(500L, ler.actionCooldownRemaining("dress_wounds", 1100L));
    }

    @Test
    void socialHeartAwardRespectsPairWindowAndGlobalCapOfTwoPer24000Ticks() {
        FieldRecords records = new FieldRecords();
        FieldRecords.PlayerRecord pr = records.getOrCreatePlayer(UUID.randomUUID());
        UUID t1 = UUID.randomUUID();
        UUID t2 = UUID.randomUUID();
        UUID t3 = UUID.randomUUID();

        // Teacher 1 awards action A at tick 100
        assertTrue(pr.canReceiveSocialHeartAward(t1, "second_wind", 100L));
        pr.markSocialHeartReceipt(t1, "second_wind", 100L);
        // Same teacher blocked within 24,000t even for a new action B
        assertFalse(pr.canReceiveSocialHeartAward(t1, "bark_guard", 200L));
        // Different teacher 2 can award action B at tick 200 (2nd global award in window)
        assertTrue(pr.canReceiveSocialHeartAward(t2, "bark_guard", 200L));
        pr.markSocialHeartReceipt(t2, "bark_guard", 200L);
        // Global cap of 2 in 24,000t blocks teacher 3 for action C at tick 300
        assertFalse(pr.canReceiveSocialHeartAward(t3, "helping_hand", 300L));
        // After 24,000t since tick 100 (tick 24,100), one global slot opens for teacher 3
        assertTrue(pr.canReceiveSocialHeartAward(t3, "helping_hand", 24_100L));
    }

    @Test
    void economySaturationRefusesNovelSpellAt256LiveEntries() {
        FieldRecords records = new FieldRecords();
        FieldRecords.EconomyRecord er = records.getOrCreateEconomy(UUID.randomUUID());
        for (int i = 0; i < FieldRecords.MAX_SPELL_DEADLINES; i++) {
            assertTrue(er.startSpellCooldown(ResourceLocation.fromNamespaceAndPath("test", "spell_" + i), 100L, 500L));
        }
        ResourceLocation novel = ResourceLocation.fromNamespaceAndPath("test", "overflow");
        assertTrue(er.isSaturatedForNewSpell(novel, 150L));
        assertFalse(er.startSpellCooldown(novel, 150L, 500L));
        // Once expired at tick 700, pruning frees capacity.
        assertFalse(er.isSaturatedForNewSpell(novel, 700L));
        assertTrue(er.startSpellCooldown(novel, 700L, 500L));
    }

    @Test
    void futureSchemaOpensReadOnlyAndCorruptEntryIsQuarantined() {
        CompoundTag future = new CompoundTag();
        future.putInt("schema", FieldRecords.SCHEMA_VERSION + 1);
        ListTag badActors = new ListTag();
        badActors.add(new CompoundTag()); // missing UUID -> corrupt
        future.put("actors", badActors);

        FieldRecords loaded = FieldRecords.load(future);
        assertTrue(loaded.isReadOnly());
        assertEquals(1, loaded.quarantinedCount());
        assertEquals(0, loaded.actorCount());
    }

    @Test
    void compactionPrunesDeadOrdinaryActorsButRetainsMcaDormantHistory() {
        FieldRecords records = new FieldRecords();
        UUID vanillaId = UUID.randomUUID();
        UUID mcaId = UUID.randomUUID();
        UUID mcaQualifiedId = UUID.randomUUID();

        FieldRecords.ActorRecord v = records.getOrCreateActor(vanillaId, "vanilla", 1L, 100L);
        v.setConfirmedDeadAt(100L);
        FieldRecords.ActorRecord m = records.getOrCreateActor(mcaId, "mca", 1L, 100L);
        m.setConfirmedDeadAt(100L);
        FieldRecords.ActorRecord mq = records.getOrCreateActor(mcaQualifiedId, "mca_resident:mca:male_villager", 1L, 100L);
        mq.setConfirmedDeadAt(100L);

        records.compactBatch(100L + FieldRecords.DEAD_ORDINARY_PRUNE_TICKS);
        assertNull(records.peekActor(vanillaId), "confirmed dead ordinary actor past 24,000t should prune");
        assertNotNull(records.peekActor(mcaId), "MCA dormant history must be retained for verified revival");
        assertNotNull(records.peekActor(mcaQualifiedId), "MCA identity-domain dormant history must be retained for verified revival");
    }

    /** MN-AUD-009: >64 live EconomyRecords must not starve compaction of dead/unloaded orphan EconomyRecords. */
    @Test
    void orphanDeadCasterEconomyRecordsCompactWithoutStarvingBehind64LiveEntries() {
        FieldRecords records = new FieldRecords();
        java.util.Set<UUID> loadedMobs = new java.util.HashSet<>();
        java.util.List<UUID> orphans = new java.util.ArrayList<>();

        for (int i = 0; i < 80; i++) {
            UUID live = UUID.randomUUID();
            loadedMobs.add(live);
            records.getOrCreateEconomy(live).markInitialized(100.0D);
        }
        for (int i = 0; i < 80; i++) {
            UUID orphan = UUID.randomUUID();
            orphans.add(orphan);
            FieldRecords.EconomyRecord er = records.getOrCreateEconomy(orphan);
            er.markInitialized(50.0D);
            er.startSpellCooldown(HEAL, 100L, 40L);
        }

        long afterPrune = 100L + 40L + FieldRecords.DEAD_ORDINARY_PRUNE_TICKS + 10L;
        for (int pass = 0; pass < 4; pass++) {
            records.compactBatch(afterPrune, loadedMobs::contains);
        }
        for (UUID orphan : orphans) {
            assertNull(records.peekEconomy(orphan), "unloaded expired orphan EconomyRecord must be compacted");
        }
        for (UUID live : loadedMobs) {
            assertNotNull(records.peekEconomy(live), "currently loaded mob EconomyRecord must be retained");
        }
    }

    /** MN-AUD-017: latched once=true encounter phases survive FieldRecords NBT save/load and clear cleanly. */
    @Test
    void latchedPhasesPersistAcrossSaveLoadAndClearOnReset() {
        FieldRecords records = new FieldRecords();
        UUID bossId = UUID.randomUUID();
        FieldRecords.EconomyRecord er = records.getOrCreateEconomy(bossId);
        assertTrue(er.addLatchedPhase("enraged"));
        assertTrue(er.latchedPhasesSnapshot().contains("enraged"));

        FieldRecords loaded = FieldRecords.load(records.save(new CompoundTag()));
        FieldRecords.EconomyRecord ler = loaded.peekEconomy(bossId);
        assertNotNull(ler);
        assertTrue(ler.latchedPhasesSnapshot().contains("enraged"));

        ler.clearLatchedPhases();
        assertTrue(ler.latchedPhasesSnapshot().isEmpty());
    }
}
