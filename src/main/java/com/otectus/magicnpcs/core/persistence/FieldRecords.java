package com.otectus.magicnpcs.core.persistence;

import com.otectus.magicnpcs.MagicNpcs;
import com.otectus.magicnpcs.core.assignment.StableSampler;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Durable per-world storage for field lessons, player knowledge, actor seeds/samples/supplies/locks,
 * and caster economy snapshots (R08, A10).
 *
 * <p>Stored in Overworld {@code DimensionDataStorage} under key {@value #DATA_NAME}, schema
 * {@value #SCHEMA_VERSION}. All timestamps are Overworld monotonic game time. Never stores entity
 * references, level references, live paths, callbacks, or optional-mod data types.
 */
public final class FieldRecords extends SavedData {

    public static final String DATA_NAME = "magicnpcs_field";
    public static final int SCHEMA_VERSION = 1;

    public static final int MAX_ACTIVE_LEARNED = 256;
    public static final int MAX_DORMANT_LEARNED = 256;
    public static final int MAX_SCHOOLS_PER_ACTOR = 32;
    public static final int MAX_PICKS_PER_SCHOOL = 32;
    public static final int MAX_SPELL_DEADLINES = 256;
    public static final int MAX_LATCHED_PHASES = 16;
    public static final int MAX_TEACHER_AWARD_ENTRIES = 256;
    public static final long SOCIAL_WINDOW_TICKS = 24_000L;
    public static final long DEAD_ORDINARY_PRUNE_TICKS = 24_000L;
    public static final int COMPACT_BATCH_SIZE = 64;
    public static final int COMPACT_INTERVAL_TICKS = 1_200;

    private final boolean readOnly;
    private final int loadedSchema;
    private final Map<UUID, PlayerRecord> players = new LinkedHashMap<>();
    private final Map<UUID, ActorRecord> actors = new LinkedHashMap<>();
    private final Map<UUID, EconomyRecord> economies = new LinkedHashMap<>();
    private final List<CompoundTag> quarantined = new ArrayList<>();
    private int compactCursor = 0;
    private int economyCompactCursor = 0;

    public FieldRecords() {
        this(false, SCHEMA_VERSION);
    }

    private FieldRecords(boolean readOnly, int loadedSchema) {
        this.readOnly = readOnly;
        this.loadedSchema = loadedSchema;
    }

    /** Retrieve (or create) the Overworld {@link FieldRecords} datastore for {@code server}. */
    public static FieldRecords get(MinecraftServer server) {
        if (server == null) {
            return null;
        }
        ServerLevel overworld = server.overworld();
        if (overworld == null) {
            return null;
        }
        return overworld.getDataStorage().computeIfAbsent(
                new SavedData.Factory<>(FieldRecords::new, FieldRecords::load), DATA_NAME);
    }

    /** Convenience accessor from any level on the logical server. */
    public static FieldRecords get(ServerLevel level) {
        return level == null ? null : get(level.getServer());
    }

    public boolean isReadOnly() { return readOnly; }
    public int loadedSchema() { return loadedSchema; }
    public int quarantinedCount() { return quarantined.size(); }
    public int playerCount() { return players.size(); }
    public int actorCount() { return actors.size(); }
    public int economyCount() { return economies.size(); }

    public void markModified() {
        if (!readOnly) {
            setDirty();
        }
    }

    // --- Player records --------------------------------------------------------------------------

    public PlayerRecord peekPlayer(UUID playerId) {
        return playerId == null ? null : players.get(playerId);
    }

    public PlayerRecord getOrCreatePlayer(UUID playerId) {
        PlayerRecord existing = players.get(playerId);
        if (existing != null) {
            return existing;
        }
        PlayerRecord created = new PlayerRecord(playerId);
        if (!readOnly) {
            players.put(playerId, created);
            setDirty();
        }
        return created;
    }

    // --- Actor records ---------------------------------------------------------------------------

    /** Read-only peek: never creates a record for an untouched mob. */
    public ActorRecord peekActor(UUID actorId) {
        return actorId == null ? null : actors.get(actorId);
    }

    /** Create or return an enrolled actor record with a stable deterministic seed. */
    public ActorRecord getOrCreateActor(UUID actorId, String domain, long worldSeed, long now) {
        ActorRecord existing = actors.get(actorId);
        if (existing != null) {
            if (domain != null && !domain.isEmpty() && (existing.domain == null || existing.domain.isEmpty())) {
                existing.domain = domain;
            }
            existing.lastSeenTick = Math.max(existing.lastSeenTick, now);
            return existing;
        }
        ActorRecord created = new ActorRecord(actorId, domain, StableSampler.initialActorSeed(actorId, worldSeed));
        created.lastSeenTick = now;
        if (!readOnly) {
            actors.put(actorId, created);
            setDirty();
        }
        return created;
    }

    // --- Economy records -------------------------------------------------------------------------

    /** Read-only peek: never creates an economy record for an untouched mob. */
    public EconomyRecord peekEconomy(UUID actorId) {
        return actorId == null ? null : economies.get(actorId);
    }

    public EconomyRecord getOrCreateEconomy(UUID actorId) {
        EconomyRecord existing = economies.get(actorId);
        if (existing != null) {
            return existing;
        }
        EconomyRecord created = new EconomyRecord(actorId);
        if (!readOnly) {
            economies.put(actorId, created);
            setDirty();
        }
        return created;
    }

    /** Remove an economy record explicitly (e.g., on permanent death of a non-enrolled caster). */
    public boolean removeEconomy(UUID actorId) {
        if (readOnly || actorId == null) {
            return false;
        }
        if (economies.remove(actorId) != null) {
            setDirty();
            return true;
        }
        return false;
    }

    // --- Batched compaction (§13 R08: 64 records every 1,200 ticks) ------------------------------

    public int compactBatch(long now) {
        return compactBatch(now, id -> false);
    }

    public int compactBatch(long now, java.util.function.Predicate<UUID> isLiveActor) {
        if (readOnly) {
            return 0;
        }
        int processed = 0;
        boolean changed = false;

        // Opportunistically prune expired deadlines & dead non-MCA actor records in bounded batches.
        List<UUID> actorKeys = new ArrayList<>(actors.keySet());
        int totalActors = actorKeys.size();
        if (totalActors > 0) {
            int start = Math.floorMod(compactCursor, totalActors);
            int limit = Math.min(COMPACT_BATCH_SIZE, totalActors);
            for (int i = 0; i < limit; i++) {
                UUID id = actorKeys.get((start + i) % totalActors);
                ActorRecord rec = actors.get(id);
                if (rec == null) {
                    continue;
                }
                processed++;
                EconomyRecord econ = economies.get(id);
                if (econ != null && econ.pruneExpired(now)) {
                    changed = true;
                }
                boolean isMca = "mca".equals(rec.domain)
                        || (rec.domain != null && rec.domain.startsWith("mca_resident:"));
                if (!isMca && rec.confirmedDeadAt > 0L
                        && (now - rec.confirmedDeadAt) >= DEAD_ORDINARY_PRUNE_TICKS
                        && (econ == null || !econ.hasLiveDeadlines(now))) {
                    actors.remove(id);
                    if (econ != null) {
                        economies.remove(id);
                    }
                    changed = true;
                }
            }
            compactCursor = (start + limit) % Math.max(1, actors.size());
        }

        // Fair cursor-driven sweep across economies, pruning expired entries and evicting stale
        // orphan records created by unloaded/despawned non-enrolled datapack casters.
        List<UUID> econKeys = new ArrayList<>(economies.keySet());
        int totalEcons = econKeys.size();
        if (totalEcons > 0) {
            int econStart = Math.floorMod(economyCompactCursor, totalEcons);
            int econLimit = Math.min(COMPACT_BATCH_SIZE, totalEcons);
            for (int i = 0; i < econLimit; i++) {
                UUID id = econKeys.get((econStart + i) % totalEcons);
                EconomyRecord econ = economies.get(id);
                if (econ == null) {
                    continue;
                }
                if (econ.pruneExpired(now)) {
                    changed = true;
                }
                if (!actors.containsKey(id)
                        && (isLiveActor == null || !isLiveActor.test(id))
                        && !econ.hasLiveDeadlines(now)
                        && !econ.hasLatchedPhases()
                        && (now - econ.lastTouchedTick()) >= DEAD_ORDINARY_PRUNE_TICKS) {
                    economies.remove(id);
                    changed = true;
                }
            }
            economyCompactCursor = (econStart + econLimit) % Math.max(1, economies.size());
        }

        // Prune expired social timestamps on players.
        for (PlayerRecord pr : players.values()) {
            if (pr.pruneExpiredSocial(now)) {
                changed = true;
            }
        }

        if (changed) {
            setDirty();
        }
        return processed;
    }

    // --- Serialization ---------------------------------------------------------------------------

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        return save(tag);
    }

    public CompoundTag save(CompoundTag tag) {
        tag.putInt("schema", readOnly ? loadedSchema : SCHEMA_VERSION);

        ListTag playerList = new ListTag();
        for (PlayerRecord pr : players.values()) {
            playerList.add(pr.toTag());
        }
        tag.put("players", playerList);

        ListTag actorList = new ListTag();
        for (ActorRecord ar : actors.values()) {
            actorList.add(ar.toTag());
        }
        tag.put("actors", actorList);

        ListTag econList = new ListTag();
        for (EconomyRecord er : economies.values()) {
            econList.add(er.toTag());
        }
        tag.put("economies", econList);

        if (!quarantined.isEmpty()) {
            ListTag qList = new ListTag();
            for (CompoundTag q : quarantined) {
                qList.add(q.copy());
            }
            tag.put("quarantined", qList);
        }
        return tag;
    }

    public static FieldRecords load(CompoundTag tag, HolderLookup.Provider registries) {
        return load(tag);
    }

    public static FieldRecords load(CompoundTag tag) {
        int schema = tag.contains("schema", Tag.TAG_INT) ? tag.getInt("schema") : SCHEMA_VERSION;
        boolean ro = schema > SCHEMA_VERSION;
        if (ro) {
            MagicNpcs.LOGGER.warn("magicnpcs_field datastore has future schema {} (this build supports {}); "
                    + "opening read-only with new field mutations disabled.", schema, SCHEMA_VERSION);
        }
        FieldRecords records = new FieldRecords(ro, schema);

        if (tag.contains("quarantined", Tag.TAG_LIST)) {
            ListTag qList = tag.getList("quarantined", Tag.TAG_COMPOUND);
            for (int i = 0; i < qList.size(); i++) {
                records.quarantined.add(qList.getCompound(i).copy());
            }
        }

        int badCount = 0;
        if (tag.contains("players", Tag.TAG_LIST)) {
            ListTag list = tag.getList("players", Tag.TAG_COMPOUND);
            for (int i = 0; i < list.size(); i++) {
                CompoundTag ct = list.getCompound(i);
                try {
                    PlayerRecord pr = PlayerRecord.fromTag(ct);
                    records.players.put(pr.playerId, pr);
                } catch (RuntimeException ex) {
                    records.quarantined.add(ct.copy());
                    badCount++;
                }
            }
        }

        if (tag.contains("actors", Tag.TAG_LIST)) {
            ListTag list = tag.getList("actors", Tag.TAG_COMPOUND);
            for (int i = 0; i < list.size(); i++) {
                CompoundTag ct = list.getCompound(i);
                try {
                    ActorRecord ar = ActorRecord.fromTag(ct);
                    records.actors.put(ar.actorId, ar);
                } catch (RuntimeException ex) {
                    records.quarantined.add(ct.copy());
                    badCount++;
                }
            }
        }

        if (tag.contains("economies", Tag.TAG_LIST)) {
            ListTag list = tag.getList("economies", Tag.TAG_COMPOUND);
            for (int i = 0; i < list.size(); i++) {
                CompoundTag ct = list.getCompound(i);
                try {
                    EconomyRecord er = EconomyRecord.fromTag(ct);
                    records.economies.put(er.actorId, er);
                } catch (RuntimeException ex) {
                    records.quarantined.add(ct.copy());
                    badCount++;
                }
            }
        }

        if (badCount > 0) {
            MagicNpcs.LOGGER.warn("Quarantined {} malformed record(s) while loading magicnpcs_field; "
                    + "all other records loaded normally.", badCount);
        }
        return records;
    }

    // --- Record types ----------------------------------------------------------------------------

    public static final class PlayerRecord {
        private final UUID playerId;
        private final Set<ResourceLocation> learned = new LinkedHashSet<>();
        private final Set<ResourceLocation> dormant = new LinkedHashSet<>();
        private final Set<String> creditedActions = new LinkedHashSet<>();
        private boolean acceptHelp = false;
        private final List<Long> recentSocialAwardTicks = new ArrayList<>(2);
        private final Map<UUID, Long> teacherAwardTicks = new LinkedHashMap<>();
        private long revision = 0L;

        public PlayerRecord(UUID playerId) {
            this.playerId = playerId;
        }

        public UUID playerId() { return playerId; }
        public Set<ResourceLocation> learned() { return Set.copyOf(learned); }
        public Set<ResourceLocation> dormant() { return Set.copyOf(dormant); }
        public Set<String> creditedActions() { return Set.copyOf(creditedActions); }
        public boolean acceptHelp() { return acceptHelp; }
        public void setAcceptHelp(boolean value) {
            if (this.acceptHelp != value) {
                this.acceptHelp = value;
                this.revision++;
            }
        }
        public long revision() { return revision; }

        public boolean knows(ResourceLocation lessonId) {
            return lessonId != null && (learned.contains(lessonId) || dormant.contains(lessonId));
        }

        public boolean addLearned(ResourceLocation lessonId) {
            if (lessonId == null || learned.contains(lessonId)) {
                return false;
            }
            if (learned.size() >= MAX_ACTIVE_LEARNED) {
                return false;
            }
            dormant.remove(lessonId);
            learned.add(lessonId);
            revision++;
            return true;
        }

        /** Move an unrecognized optional lesson id to dormant storage without erasing player history. */
        public void markDormant(ResourceLocation lessonId) {
            if (lessonId != null && learned.remove(lessonId) && dormant.size() < MAX_DORMANT_LEARNED) {
                dormant.add(lessonId);
            }
        }

        public boolean hasCreditedAction(String actionKey) {
            return actionKey != null && creditedActions.contains(actionKey);
        }

        /**
         * Check whether a one-time social heart award is permitted under §8 R12:
         * - actionKey has not been credited before;
         * - same teacher/player pair has had no award in previous 24,000 ticks;
         * - global per-player cap of 2 awards in rolling 24,000 ticks is free.
         */
        public boolean canReceiveSocialHeartAward(UUID teacherId, String actionKey, long now) {
            if (teacherId == null || actionKey == null || creditedActions.contains(actionKey)) {
                return false;
            }
            pruneExpiredSocial(now);
            Long lastForTeacher = teacherAwardTicks.get(teacherId);
            if (lastForTeacher != null && (now - lastForTeacher) < SOCIAL_WINDOW_TICKS) {
                return false;
            }
            return recentSocialAwardTicks.size() < 2;
        }

        /**
         * Mark the social heart receipt BEFORE invoking the host callback (irreversible receipt, §8 R12).
         */
        public void markSocialHeartReceipt(UUID teacherId, String actionKey, long now) {
            pruneExpiredSocial(now);
            if (creditedActions.size() >= MAX_ACTIVE_LEARNED && !creditedActions.contains(actionKey)) {
                Iterator<String> cit = creditedActions.iterator();
                if (cit.hasNext()) {
                    cit.next();
                    cit.remove();
                }
            }
            creditedActions.add(actionKey);
            recentSocialAwardTicks.add(now);
            while (recentSocialAwardTicks.size() > 2) {
                recentSocialAwardTicks.remove(0);
            }
            if (teacherAwardTicks.size() >= MAX_TEACHER_AWARD_ENTRIES && !teacherAwardTicks.containsKey(teacherId)) {
                Iterator<UUID> it = teacherAwardTicks.keySet().iterator();
                if (it.hasNext()) {
                    it.next();
                    it.remove();
                }
            }
            teacherAwardTicks.put(teacherId, now);
            revision++;
        }

        public boolean pruneExpiredSocial(long now) {
            boolean changed = false;
            Iterator<Long> lit = recentSocialAwardTicks.iterator();
            while (lit.hasNext()) {
                if ((now - lit.next()) >= SOCIAL_WINDOW_TICKS) {
                    lit.remove();
                    changed = true;
                }
            }
            Iterator<Map.Entry<UUID, Long>> mit = teacherAwardTicks.entrySet().iterator();
            while (mit.hasNext()) {
                if ((now - mit.next().getValue()) >= SOCIAL_WINDOW_TICKS) {
                    mit.remove();
                    changed = true;
                }
            }
            return changed;
        }

        CompoundTag toTag() {
            CompoundTag t = new CompoundTag();
            t.putUUID("id", playerId);
            t.putBoolean("acceptHelp", acceptHelp);
            t.putLong("rev", revision);
            t.put("learned", rlSetToList(learned));
            t.put("dormant", rlSetToList(dormant));
            ListTag cred = new ListTag();
            for (String s : creditedActions) {
                cred.add(StringTag.valueOf(s));
            }
            t.put("credited", cred);
            long[] socialArr = new long[recentSocialAwardTicks.size()];
            for (int i = 0; i < recentSocialAwardTicks.size(); i++) {
                socialArr[i] = recentSocialAwardTicks.get(i);
            }
            t.putLongArray("socialTicks", socialArr);
            ListTag teachers = new ListTag();
            for (Map.Entry<UUID, Long> e : teacherAwardTicks.entrySet()) {
                CompoundTag te = new CompoundTag();
                te.putUUID("t", e.getKey());
                te.putLong("at", e.getValue());
                teachers.add(te);
            }
            t.put("teacherAwards", teachers);
            return t;
        }

        static PlayerRecord fromTag(CompoundTag t) {
            if (!t.hasUUID("id")) {
                throw new IllegalArgumentException("missing player UUID");
            }
            PlayerRecord pr = new PlayerRecord(t.getUUID("id"));
            pr.acceptHelp = t.getBoolean("acceptHelp");
            pr.revision = Math.max(0L, t.getLong("rev"));
            readRlSet(t.getList("learned", Tag.TAG_STRING), pr.learned, MAX_ACTIVE_LEARNED);
            readRlSet(t.getList("dormant", Tag.TAG_STRING), pr.dormant, MAX_DORMANT_LEARNED);
            ListTag cred = t.getList("credited", Tag.TAG_STRING);
            for (int i = 0; i < cred.size() && i < MAX_ACTIVE_LEARNED; i++) {
                String s = cred.getString(i);
                if (!s.isBlank()) {
                    pr.creditedActions.add(s);
                }
            }
            for (long l : t.getLongArray("socialTicks")) {
                if (pr.recentSocialAwardTicks.size() < 2) {
                    pr.recentSocialAwardTicks.add(l);
                }
            }
            ListTag teachers = t.getList("teacherAwards", Tag.TAG_COMPOUND);
            for (int i = 0; i < teachers.size() && pr.teacherAwardTicks.size() < MAX_TEACHER_AWARD_ENTRIES; i++) {
                CompoundTag te = teachers.getCompound(i);
                if (te.hasUUID("t")) {
                    pr.teacherAwardTicks.put(te.getUUID("t"), te.getLong("at"));
                }
            }
            return pr;
        }
    }

    public static final class ActorRecord {
        private final UUID actorId;
        private String domain;
        private long seed;
        private int rerollCount;
        private ResourceLocation lastProfession;
        private ResourceLocation suspendedAutoSchool;
        private boolean suspendedAutoNonCaster;
        private ResourceLocation suspendedAutoProfession;
        private final Map<ResourceLocation, List<ResourceLocation>> sampledBySchool = new LinkedHashMap<>();
        private ResourceLocation equippedLesson;
        private UUID lessonTrainer;
        private boolean demonstrated;
        private int wrapUses;
        private UUID changeLockOwner;
        private long changeLockUntil;
        private long lastEditAt;
        private long teacherCooldownUntil;
        private long lastRescueMoodTick = Long.MIN_VALUE;
        private long revision = 0L;
        private long lastSeenTick = 0L;
        private long confirmedDeadAt = 0L;
        // Optional compact MCA intent backup for verified same-identity revival (§13 R08).
        private String mcaBackupMode;
        private ResourceLocation mcaBackupSchool;
        private ResourceLocation mcaBackupSource;

        public ActorRecord(UUID actorId, String domain, long seed) {
            this.actorId = actorId;
            this.domain = domain == null ? "" : domain;
            this.seed = seed;
        }

        public UUID actorId() { return actorId; }
        public String domain() { return domain; }
        public void setDomain(String domain) { this.domain = domain == null ? "" : domain; }
        public long seed() { return seed; }
        public void rotateSeedForReroll() {
            this.seed = StableSampler.rotateForReroll(this.seed, this.rerollCount++);
            this.sampledBySchool.clear();
            this.revision++;
        }

        public ResourceLocation lastProfession() { return lastProfession; }
        public void setLastProfession(ResourceLocation prof) { this.lastProfession = prof; }

        public ResourceLocation suspendedAutoSchool() { return suspendedAutoSchool; }
        public boolean suspendedAutoNonCaster() { return suspendedAutoNonCaster; }
        public ResourceLocation suspendedAutoProfession() { return suspendedAutoProfession; }
        public boolean hasSuspendedAutoDecision() {
            return suspendedAutoSchool != null || suspendedAutoNonCaster;
        }
        public void saveSuspendedAuto(ResourceLocation school, boolean nonCaster, ResourceLocation profession) {
            this.suspendedAutoSchool = school;
            this.suspendedAutoNonCaster = nonCaster;
            this.suspendedAutoProfession = profession;
        }
        public void clearSuspendedAuto() {
            this.suspendedAutoSchool = null;
            this.suspendedAutoNonCaster = false;
            this.suspendedAutoProfession = null;
        }

        public List<ResourceLocation> sampledPicks(ResourceLocation schoolId) {
            List<ResourceLocation> picks = sampledBySchool.get(schoolId);
            return picks == null ? List.of() : List.copyOf(picks);
        }

        public void setSampledPicks(ResourceLocation schoolId, List<ResourceLocation> picks) {
            if (schoolId == null) {
                return;
            }
            if (picks == null || picks.isEmpty()) {
                sampledBySchool.remove(schoolId);
                return;
            }
            if (sampledBySchool.size() >= MAX_SCHOOLS_PER_ACTOR && !sampledBySchool.containsKey(schoolId)) {
                Iterator<ResourceLocation> it = sampledBySchool.keySet().iterator();
                if (it.hasNext()) {
                    it.next();
                    it.remove();
                }
            }
            List<ResourceLocation> bounded = picks.size() > MAX_PICKS_PER_SCHOOL
                    ? List.copyOf(picks.subList(0, MAX_PICKS_PER_SCHOOL))
                    : List.copyOf(picks);
            sampledBySchool.put(schoolId, new ArrayList<>(bounded));
        }

        public ResourceLocation equippedLesson() { return equippedLesson; }
        public UUID lessonTrainer() { return lessonTrainer; }
        public boolean demonstrated() { return demonstrated; }
        public void equipLesson(ResourceLocation lessonId, UUID trainerId) {
            boolean changed = !java.util.Objects.equals(this.equippedLesson, lessonId);
            this.equippedLesson = lessonId;
            this.lessonTrainer = trainerId;
            if (changed) {
                this.demonstrated = false;
            }
            this.revision++;
        }
        public void clearLesson() {
            this.equippedLesson = null;
            this.lessonTrainer = null;
            this.demonstrated = false;
            this.revision++;
        }
        public void markDemonstrated() {
            if (!this.demonstrated) {
                this.demonstrated = true;
                this.revision++;
            }
        }

        public int wrapUses() { return wrapUses; }
        public void setWrapUses(int uses) {
            int clamped = Math.max(0, uses);
            if (this.wrapUses != clamped) {
                this.wrapUses = clamped;
                this.revision++;
            }
        }
        public boolean consumeWrap() {
            if (this.wrapUses <= 0) return false;
            this.wrapUses--;
            this.revision++;
            return true;
        }
        /** Add up to {@code count} wraps without exceeding {@code cap} (preserves existing excess if cap lowered). */
        public int addWraps(int count, int cap) {
            if (count <= 0) return 0;
            int free = Math.max(0, cap - this.wrapUses);
            int actual = Math.min(count, free);
            if (actual > 0) {
                this.wrapUses += actual;
                this.revision++;
            }
            return actual;
        }
        public long lockRemaining(long now) {
            return Math.max(0L, this.changeLockUntil - now);
        }
        public long teacherCooldownRemaining(long now) {
            return Math.max(0L, this.teacherCooldownUntil - now);
        }

        public UUID changeLockOwner() { return changeLockOwner; }
        public long changeLockUntil() { return changeLockUntil; }
        public long lastEditAt() { return lastEditAt; }
        public void recordEdit(UUID editorId, long now, long lockTicks, boolean acquireLock) {
            this.lastEditAt = now;
            if (acquireLock && editorId != null && lockTicks > 0L) {
                this.changeLockOwner = editorId;
                this.changeLockUntil = saturatingAdd(now, lockTicks);
            }
            this.revision++;
        }
        public void clearChangeLock() {
            this.changeLockOwner = null;
            this.changeLockUntil = 0L;
            this.revision++;
        }

        public long teacherCooldownUntil() { return teacherCooldownUntil; }
        public void setTeacherCooldownUntil(long until) { this.teacherCooldownUntil = Math.max(this.teacherCooldownUntil, until); }

        public long lastRescueMoodTick() { return lastRescueMoodTick; }
        public void setLastRescueMoodTick(long tick) { this.lastRescueMoodTick = tick; }

        public long revision() { return revision; }
        public void bumpRevision() { this.revision++; }
        public long lastSeenTick() { return lastSeenTick; }
        public void setLastSeenTick(long tick) { this.lastSeenTick = Math.max(this.lastSeenTick, tick); }
        public long confirmedDeadAt() { return confirmedDeadAt; }
        public void setConfirmedDeadAt(long tick) { this.confirmedDeadAt = tick; }

        public String mcaBackupMode() { return mcaBackupMode; }
        public ResourceLocation mcaBackupSchool() { return mcaBackupSchool; }
        public ResourceLocation mcaBackupSource() { return mcaBackupSource; }
        public void setMcaIntentBackup(String mode, ResourceLocation school, ResourceLocation source) {
            this.mcaBackupMode = mode;
            this.mcaBackupSchool = school;
            this.mcaBackupSource = source;
        }

        CompoundTag toTag() {
            CompoundTag t = new CompoundTag();
            t.putUUID("id", actorId);
            t.putString("domain", domain);
            t.putLong("seed", seed);
            t.putInt("rerolls", rerollCount);
            if (lastProfession != null) t.putString("lastProf", lastProfession.toString());
            if (suspendedAutoSchool != null) t.putString("autoSchool", suspendedAutoSchool.toString());
            if (suspendedAutoNonCaster) t.putBoolean("autoNone", true);
            if (suspendedAutoProfession != null) t.putString("autoProf", suspendedAutoProfession.toString());
            if (!sampledBySchool.isEmpty()) {
                CompoundTag samp = new CompoundTag();
                for (Map.Entry<ResourceLocation, List<ResourceLocation>> e : sampledBySchool.entrySet()) {
                    samp.put(e.getKey().toString(), rlListToTag(e.getValue()));
                }
                t.put("sampled", samp);
            }
            if (equippedLesson != null) t.putString("lesson", equippedLesson.toString());
            if (lessonTrainer != null) t.putUUID("trainer", lessonTrainer);
            if (demonstrated) t.putBoolean("demo", true);
            if (wrapUses > 0) t.putInt("wraps", wrapUses);
            if (changeLockOwner != null) t.putUUID("lockOwner", changeLockOwner);
            if (changeLockUntil > 0L) t.putLong("lockUntil", changeLockUntil);
            if (lastEditAt > 0L) t.putLong("lastEdit", lastEditAt);
            if (teacherCooldownUntil > 0L) t.putLong("teachCd", teacherCooldownUntil);
            if (lastRescueMoodTick > Long.MIN_VALUE) t.putLong("rescueMoodAt", lastRescueMoodTick);
            t.putLong("rev", revision);
            t.putLong("seen", lastSeenTick);
            if (confirmedDeadAt > 0L) t.putLong("deadAt", confirmedDeadAt);
            if (mcaBackupMode != null) t.putString("mcaMode", mcaBackupMode);
            if (mcaBackupSchool != null) t.putString("mcaSchool", mcaBackupSchool.toString());
            if (mcaBackupSource != null) t.putString("mcaSource", mcaBackupSource.toString());
            return t;
        }

        static ActorRecord fromTag(CompoundTag t) {
            if (!t.hasUUID("id")) {
                throw new IllegalArgumentException("missing actor UUID");
            }
            ActorRecord ar = new ActorRecord(t.getUUID("id"), t.getString("domain"), t.getLong("seed"));
            ar.rerollCount = Math.max(0, t.getInt("rerolls"));
            ar.lastProfession = parseRl(t.getString("lastProf"));
            ar.suspendedAutoSchool = parseRl(t.getString("autoSchool"));
            ar.suspendedAutoNonCaster = t.getBoolean("autoNone");
            ar.suspendedAutoProfession = parseRl(t.getString("autoProf"));
            if (t.contains("sampled", Tag.TAG_COMPOUND)) {
                CompoundTag samp = t.getCompound("sampled");
                for (String key : samp.getAllKeys()) {
                    if (ar.sampledBySchool.size() >= MAX_SCHOOLS_PER_ACTOR) break;
                    ResourceLocation sk = ResourceLocation.tryParse(key);
                    if (sk == null) continue;
                    List<ResourceLocation> list = new ArrayList<>();
                    ListTag lt = samp.getList(key, Tag.TAG_STRING);
                    for (int i = 0; i < lt.size() && list.size() < MAX_PICKS_PER_SCHOOL; i++) {
                        ResourceLocation sp = ResourceLocation.tryParse(lt.getString(i));
                        if (sp != null) list.add(sp);
                    }
                    if (!list.isEmpty()) ar.sampledBySchool.put(sk, list);
                }
            }
            ar.equippedLesson = parseRl(t.getString("lesson"));
            ar.lessonTrainer = t.hasUUID("trainer") ? t.getUUID("trainer") : null;
            ar.demonstrated = t.getBoolean("demo");
            ar.wrapUses = Math.max(0, t.getInt("wraps"));
            ar.changeLockOwner = t.hasUUID("lockOwner") ? t.getUUID("lockOwner") : null;
            ar.changeLockUntil = Math.max(0L, t.getLong("lockUntil"));
            ar.lastEditAt = Math.max(0L, t.getLong("lastEdit"));
            ar.teacherCooldownUntil = Math.max(0L, t.getLong("teachCd"));
            ar.lastRescueMoodTick = t.contains("rescueMoodAt", Tag.TAG_LONG)
                    ? t.getLong("rescueMoodAt") : Long.MIN_VALUE;
            ar.revision = Math.max(0L, t.getLong("rev"));
            ar.lastSeenTick = Math.max(0L, t.getLong("seen"));
            ar.confirmedDeadAt = Math.max(0L, t.getLong("deadAt"));
            ar.mcaBackupMode = t.contains("mcaMode", Tag.TAG_STRING) ? t.getString("mcaMode") : null;
            ar.mcaBackupSchool = parseRl(t.getString("mcaSchool"));
            ar.mcaBackupSource = parseRl(t.getString("mcaSource"));
            return ar;
        }
    }

    public static final class EconomyRecord {
        private final UUID actorId;
        private boolean initialized;
        private double lastManagedMana = -1.0D;
        private final Map<ResourceLocation, Long> spellReadyAt = new HashMap<>();
        private final Map<String, Long> actionReadyAt = new HashMap<>();
        private final Set<String> latchedPhases = new LinkedHashSet<>();
        private long guardRecoveryUntil;
        private long sharedRecoveryUntil;
        private long recipientCareUntil;
        private long lastAcceptedSequence;
        private long lastTouchedTick;

        public EconomyRecord(UUID actorId) {
            this.actorId = actorId;
        }

        public UUID actorId() { return actorId; }
        public long lastTouchedTick() { return lastTouchedTick; }
        public void touch(long now) { this.lastTouchedTick = Math.max(this.lastTouchedTick, now); }
        public boolean initialized() { return initialized; }
        public void markInitialized(double mana) {
            this.initialized = true;
            setLastManagedMana(mana);
        }

        public double lastManagedMana() { return lastManagedMana; }
        public void setLastManagedMana(double mana) {
            if (Double.isFinite(mana)) {
                this.lastManagedMana = Math.max(0.0D, mana);
            }
        }

        public boolean hasLatchedPhases() {
            return !latchedPhases.isEmpty();
        }

        public Set<String> latchedPhasesSnapshot() {
            return Set.copyOf(latchedPhases);
        }

        public boolean addLatchedPhase(String phaseId) {
            if (phaseId == null) {
                return false;
            }
            String trimmed = phaseId.trim();
            if (trimmed.isEmpty()) {
                return false;
            }
            if (!latchedPhases.contains(trimmed) && latchedPhases.size() >= MAX_LATCHED_PHASES) {
                return false;
            }
            return latchedPhases.add(trimmed);
        }

        public boolean clearLatchedPhases() {
            if (latchedPhases.isEmpty()) {
                return false;
            }
            latchedPhases.clear();
            return true;
        }

        public boolean retainLatchedPhases(Set<String> validIds) {
            if (validIds == null || validIds.isEmpty()) {
                return clearLatchedPhases();
            }
            return latchedPhases.retainAll(validIds);
        }

        public long spellCooldownRemaining(ResourceLocation canonicalSpellId, long now) {
            if (canonicalSpellId == null) return 0L;
            Long ready = spellReadyAt.get(canonicalSpellId);
            return ready == null ? 0L : Math.max(0L, ready - now);
        }

        /**
         * True when the spell deadline map is truly saturated at {@value #MAX_SPELL_DEADLINES} live
         * entries and {@code canonicalSpellId} is a novel key not yet present (§13 R08).
         */
        public boolean isSaturatedForNewSpell(ResourceLocation canonicalSpellId, long now) {
            if (canonicalSpellId == null || spellReadyAt.containsKey(canonicalSpellId)) {
                return false;
            }
            if (spellReadyAt.size() < MAX_SPELL_DEADLINES) {
                return false;
            }
            pruneExpired(now);
            return spellReadyAt.size() >= MAX_SPELL_DEADLINES;
        }

        /** Record a spell cooldown deadline (retaining max on merge, saturating arithmetic). */
        public boolean startSpellCooldown(ResourceLocation canonicalSpellId, long now, long durationTicks) {
            if (canonicalSpellId == null) return false;
            if (isSaturatedForNewSpell(canonicalSpellId, now)) {
                return false;
            }
            touch(now);
            long ready = saturatingAdd(now, Math.max(0L, durationTicks));
            spellReadyAt.merge(canonicalSpellId, ready, Math::max);
            return true;
        }

        public void mergeSpellDeadline(ResourceLocation canonicalSpellId, long readyAt, long now) {
            if (canonicalSpellId == null || readyAt <= now) return;
            if (isSaturatedForNewSpell(canonicalSpellId, now)) return;
            touch(now);
            spellReadyAt.merge(canonicalSpellId, readyAt, Math::max);
        }

        public void clearSpellCooldown(ResourceLocation canonicalSpellId) {
            if (canonicalSpellId != null) {
                spellReadyAt.remove(canonicalSpellId);
            }
        }

        public Map<ResourceLocation, Long> spellDeadlinesSnapshot() {
            return Map.copyOf(spellReadyAt);
        }

        public long actionCooldownRemaining(String actionKey, long now) {
            if (actionKey == null) return 0L;
            Long ready = actionReadyAt.get(actionKey);
            return ready == null ? 0L : Math.max(0L, ready - now);
        }

        public void startActionCooldown(String actionKey, long now, long durationTicks) {
            if (actionKey == null) return;
            if (!actionReadyAt.containsKey(actionKey) && actionReadyAt.size() >= MAX_SPELL_DEADLINES) {
                pruneExpired(now);
                if (actionReadyAt.size() >= MAX_SPELL_DEADLINES) {
                    return;
                }
            }
            touch(now);
            actionReadyAt.merge(actionKey, saturatingAdd(now, Math.max(0L, durationTicks)), Math::max);
        }

        public long guardRecoveryRemaining(long now) {
            return Math.max(0L, guardRecoveryUntil - now);
        }

        public void startGuardRecovery(long now, long durationTicks) {
            touch(now);
            this.guardRecoveryUntil = Math.max(this.guardRecoveryUntil, saturatingAdd(now, Math.max(0L, durationTicks)));
        }

        public long sharedRecoveryRemaining(long now) {
            return Math.max(0L, sharedRecoveryUntil - now);
        }

        public void startSharedRecovery(long now, long durationTicks) {
            if (durationTicks <= 0L) return;
            touch(now);
            this.sharedRecoveryUntil = Math.max(this.sharedRecoveryUntil, saturatingAdd(now, durationTicks));
        }

        public void clearSharedRecovery() {
            this.sharedRecoveryUntil = 0L;
        }

        public long recipientCareRemaining(long now) {
            return Math.max(0L, recipientCareUntil - now);
        }

        public void startRecipientCareCooldown(long now, long durationTicks) {
            touch(now);
            this.recipientCareUntil = Math.max(this.recipientCareUntil, saturatingAdd(now, Math.max(0L, durationTicks)));
        }

        public long nextAcceptedSequence() {
            return ++lastAcceptedSequence;
        }

        public long lastAcceptedSequence() { return lastAcceptedSequence; }

        /** Longest remaining cooldown across all live spell & action deadlines, for Inspect display. */
        public long longestRelevantCooldown(long now) {
            long best = Math.max(Math.max(guardRecoveryRemaining(now), sharedRecoveryRemaining(now)),
                    recipientCareRemaining(now));
            for (long ready : spellReadyAt.values()) {
                best = Math.max(best, ready - now);
            }
            for (long ready : actionReadyAt.values()) {
                best = Math.max(best, ready - now);
            }
            return Math.max(0L, best);
        }

        public boolean hasLiveDeadlines(long now) {
            return longestRelevantCooldown(now) > 0L;
        }

        public boolean pruneExpired(long now) {
            boolean changed = false;
            Iterator<Map.Entry<ResourceLocation, Long>> sit = spellReadyAt.entrySet().iterator();
            while (sit.hasNext()) {
                if (sit.next().getValue() <= now) {
                    sit.remove();
                    changed = true;
                }
            }
            Iterator<Map.Entry<String, Long>> ait = actionReadyAt.entrySet().iterator();
            while (ait.hasNext()) {
                if (ait.next().getValue() <= now) {
                    ait.remove();
                    changed = true;
                }
            }
            return changed;
        }

        CompoundTag toTag() {
            CompoundTag t = new CompoundTag();
            t.putUUID("id", actorId);
            t.putBoolean("init", initialized);
            if (lastManagedMana >= 0.0D && Double.isFinite(lastManagedMana)) {
                t.putDouble("mana", lastManagedMana);
            }
            if (!spellReadyAt.isEmpty()) {
                CompoundTag sp = new CompoundTag();
                for (Map.Entry<ResourceLocation, Long> e : spellReadyAt.entrySet()) {
                    sp.putLong(e.getKey().toString(), e.getValue());
                }
                t.put("spells", sp);
            }
            if (!actionReadyAt.isEmpty()) {
                CompoundTag ac = new CompoundTag();
                for (Map.Entry<String, Long> e : actionReadyAt.entrySet()) {
                    ac.putLong(e.getKey(), e.getValue());
                }
                t.put("actions", ac);
            }
            if (!latchedPhases.isEmpty()) {
                ListTag lp = new ListTag();
                for (String p : latchedPhases) {
                    lp.add(StringTag.valueOf(p));
                }
                t.put("latchedPhases", lp);
            }
            if (guardRecoveryUntil > 0L) t.putLong("guardRec", guardRecoveryUntil);
            if (sharedRecoveryUntil > 0L) t.putLong("sharedRec", sharedRecoveryUntil);
            if (recipientCareUntil > 0L) t.putLong("careCd", recipientCareUntil);
            if (lastAcceptedSequence > 0L) t.putLong("seq", lastAcceptedSequence);
            if (lastTouchedTick > 0L) t.putLong("touched", lastTouchedTick);
            return t;
        }

        static EconomyRecord fromTag(CompoundTag t) {
            if (!t.hasUUID("id")) {
                throw new IllegalArgumentException("missing economy UUID");
            }
            EconomyRecord er = new EconomyRecord(t.getUUID("id"));
            er.initialized = t.getBoolean("init");
            if (t.contains("mana", Tag.TAG_DOUBLE)) {
                double m = t.getDouble("mana");
                if (Double.isFinite(m) && m >= 0.0D) {
                    er.lastManagedMana = m;
                }
            }
            if (t.contains("spells", Tag.TAG_COMPOUND)) {
                CompoundTag sp = t.getCompound("spells");
                for (String key : sp.getAllKeys()) {
                    if (er.spellReadyAt.size() >= MAX_SPELL_DEADLINES) break;
                    ResourceLocation id = ResourceLocation.tryParse(key);
                    if (id != null) {
                        er.spellReadyAt.merge(id, sp.getLong(key), Math::max);
                    }
                }
            }
            if (t.contains("actions", Tag.TAG_COMPOUND)) {
                CompoundTag ac = t.getCompound("actions");
                for (String key : ac.getAllKeys()) {
                    if (er.actionReadyAt.size() >= MAX_SPELL_DEADLINES) break;
                    er.actionReadyAt.merge(key, ac.getLong(key), Math::max);
                }
            }
            if (t.contains("latchedPhases", Tag.TAG_LIST)) {
                ListTag lp = t.getList("latchedPhases", Tag.TAG_STRING);
                for (int i = 0; i < lp.size() && er.latchedPhases.size() < MAX_LATCHED_PHASES; i++) {
                    String p = lp.getString(i).trim();
                    if (!p.isEmpty()) {
                        er.latchedPhases.add(p);
                    }
                }
            }
            er.guardRecoveryUntil = Math.max(0L, t.getLong("guardRec"));
            er.sharedRecoveryUntil = Math.max(0L, t.getLong("sharedRec"));
            er.recipientCareUntil = Math.max(0L, t.getLong("careCd"));
            er.lastAcceptedSequence = Math.max(0L, t.getLong("seq"));
            er.lastTouchedTick = Math.max(0L, t.getLong("touched"));
            return er;
        }
    }

    // --- Tag helpers -----------------------------------------------------------------------------

    public static long saturatingAdd(long a, long b) {
        long sum = a + b;
        return ((a ^ sum) & (b ^ sum)) < 0 ? Long.MAX_VALUE : sum;
    }

    private static ResourceLocation parseRl(String s) {
        return (s == null || s.isEmpty()) ? null : ResourceLocation.tryParse(s);
    }

    private static ListTag rlSetToList(Set<ResourceLocation> set) {
        ListTag list = new ListTag();
        for (ResourceLocation rl : set) {
            list.add(StringTag.valueOf(rl.toString()));
        }
        return list;
    }

    private static ListTag rlListToTag(List<ResourceLocation> list) {
        ListTag out = new ListTag();
        for (ResourceLocation rl : list) {
            out.add(StringTag.valueOf(rl.toString()));
        }
        return out;
    }

    private static void readRlSet(ListTag list, Set<ResourceLocation> dest, int cap) {
        for (int i = 0; i < list.size() && dest.size() < cap; i++) {
            ResourceLocation rl = ResourceLocation.tryParse(list.getString(i));
            if (rl != null) {
                dest.add(rl);
            }
        }
    }
}
