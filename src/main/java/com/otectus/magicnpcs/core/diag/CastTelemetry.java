package com.otectus.magicnpcs.core.diag;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

/**
 * Bounded, opt-in casting & server-tick telemetry for diagnostics and regression profiling (F-01 / A1).
 *
 * <p>Always-on counters use lock-free atomics with zero per-tick logging and zero per-cast allocations.
 * Detailed trace events, per-caster/per-spell timestamp intervals, and server-tick MSPT percentiles
 * are captured only while {@link #setTraceEnabled(boolean)} is turned on, and every structure is
 * strictly bounded so memory cannot grow during long runs.
 */
public final class CastTelemetry {

    public static final int MAX_TRACE_EVENTS = 512;
    public static final int MAX_TICK_SAMPLES = 2048;
    public static final int MAX_TRACKED_CASTERS = 256;
    public static final int MAX_TIMESTAMPS_PER_KEY = 64;

    private static volatile boolean traceEnabled = false;

    // --- Always-on lightweight counters ----------------------------------------------------------
    private static final AtomicLong ATTEMPTS = new AtomicLong();
    private static final AtomicLong ACCEPTED = new AtomicLong();
    private static final AtomicLong REFUSED = new AtomicLong();
    private static final AtomicLong COMPLETED = new AtomicLong();
    private static final AtomicLong CANCELLED = new AtomicLong();
    private static final AtomicLong CHANNEL_PULSES = new AtomicLong();
    private static final AtomicLong SPELL_EXCEPTIONS = new AtomicLong();
    private static final AtomicLong SPELL_BACKOFFS = new AtomicLong();
    private static final AtomicLong RECONCILES = new AtomicLong();
    private static final AtomicLong LINE_OF_FIRE_SCANS = new AtomicLong();
    private static final AtomicLong LINE_OF_FIRE_OVERFLOWS = new AtomicLong();
    private static final AtomicLong SUPPORT_AREA_SCANS = new AtomicLong();
    private static final AtomicLong ECONOMY_SNAPSHOTS = new AtomicLong();
    private static final AtomicLong ECONOMY_DIRTY_WRITES = new AtomicLong();
    private static final AtomicLong LIVING_TICK_GOAL_SCANS = new AtomicLong();
    private static final AtomicInteger ACTIVE_SESSIONS = new AtomicInteger();

    private static final Map<String, LongAdder> REFUSE_BY_REASON = new ConcurrentHashMap<>();
    private static final Map<String, LongAdder> CANCEL_BY_REASON = new ConcurrentHashMap<>();
    private static final Map<String, LongAdder> RECONCILE_BY_OUTCOME = new ConcurrentHashMap<>();
    private static final Map<String, LongAdder> EXCEPTIONS_BY_SPELL = new ConcurrentHashMap<>();

    // --- Opt-in bounded trace ring buffer, interval trackers, and tick MSPT sampler --------------
    private static final Object TRACE_LOCK = new Object();
    private static final Deque<TraceEvent> TRACE_RING = new ArrayDeque<>(MAX_TRACE_EVENTS);
    private static final long[] TICK_DURATION_NANOS = new long[MAX_TICK_SAMPLES];
    private static int tickSampleCount = 0;
    private static int tickSampleCursor = 0;
    private static long currentTickStartNanos = 0L;

    /** casterUuid -> bounded list of accepted game-tick timestamps (aggregate cadence). */
    private static final Map<UUID, long[]> CASTER_ACCEPT_TICKS = new LinkedHashMap<>();
    private static final Map<UUID, Integer> CASTER_ACCEPT_COUNTS = new LinkedHashMap<>();
    /** "casterUuid|canonicalSpell" -> bounded list of accepted game-tick timestamps (per-spell cadence). */
    private static final Map<String, long[]> SPELL_ACCEPT_TICKS = new LinkedHashMap<>();
    private static final Map<String, Integer> SPELL_ACCEPT_COUNTS = new LinkedHashMap<>();

    private CastTelemetry() {}

    public record TraceEvent(
            long gameTick,
            String stage,
            UUID casterUuid,
            String casterType,
            String canonicalSpell,
            String loadoutSource,
            String roleOrIntent,
            String recipient,
            String driver,
            int baseCooldown,
            int effectiveCooldown,
            long nextEligibleTick,
            int decisionInterval,
            int windupTicks,
            int nativeCastTime,
            String reasonCode,
            float manaDelta,
            int activeSessions,
            int activeLeases,
            int goalGeneration
    ) {}

    public record MsptStats(int samples, double meanMs, double p50Ms, double p95Ms, double p99Ms, double maxMs) {
        public static final MsptStats EMPTY = new MsptStats(0, 0.0, 0.0, 0.0, 0.0, 0.0);

        public String format() {
            return String.format(Locale.ROOT,
                    "n=%d mean=%.3fms p50=%.3fms p95=%.3fms p99=%.3fms max=%.3fms",
                    samples, meanMs, p50Ms, p95Ms, p99Ms, maxMs);
        }
    }

    public record CadenceStats(int casts, long minIntervalTicks, double meanIntervalTicks) {
        public static final CadenceStats EMPTY = new CadenceStats(0, -1L, -1.0);
    }

    public record CounterSnapshot(
            long attempts,
            long accepted,
            long refused,
            long completed,
            long cancelled,
            long channelPulses,
            long spellExceptions,
            long spellBackoffs,
            long reconciles,
            long lineOfFireScans,
            long lineOfFireOverflows,
            long supportAreaScans,
            long economySnapshots,
            long economyDirtyWrites,
            long livingTickGoalScans,
            int activeSessions
    ) {}

    // --- Control ---------------------------------------------------------------------------------

    public static boolean isTraceEnabled() {
        return traceEnabled;
    }

    public static void setTraceEnabled(boolean enabled) {
        traceEnabled = enabled;
        if (!enabled) {
            currentTickStartNanos = 0L;
        }
    }

    /** Clear trace ring buffer, tick samples, and interval trackers without touching cumulative counters. */
    public static void clearTrace() {
        synchronized (TRACE_LOCK) {
            TRACE_RING.clear();
            tickSampleCount = 0;
            tickSampleCursor = 0;
            currentTickStartNanos = 0L;
            CASTER_ACCEPT_TICKS.clear();
            CASTER_ACCEPT_COUNTS.clear();
            SPELL_ACCEPT_TICKS.clear();
            SPELL_ACCEPT_COUNTS.clear();
        }
    }

    /** Reset all counters and trace buffers (server stop or benchmark isolation). */
    public static void reset() {
        traceEnabled = false;
        ATTEMPTS.set(0);
        ACCEPTED.set(0);
        REFUSED.set(0);
        COMPLETED.set(0);
        CANCELLED.set(0);
        CHANNEL_PULSES.set(0);
        SPELL_EXCEPTIONS.set(0);
        SPELL_BACKOFFS.set(0);
        RECONCILES.set(0);
        LINE_OF_FIRE_SCANS.set(0);
        LINE_OF_FIRE_OVERFLOWS.set(0);
        SUPPORT_AREA_SCANS.set(0);
        ECONOMY_SNAPSHOTS.set(0);
        ECONOMY_DIRTY_WRITES.set(0);
        LIVING_TICK_GOAL_SCANS.set(0);
        ACTIVE_SESSIONS.set(0);
        REFUSE_BY_REASON.clear();
        CANCEL_BY_REASON.clear();
        RECONCILE_BY_OUTCOME.clear();
        EXCEPTIONS_BY_SPELL.clear();
        clearTrace();
    }

    // --- Tick MSPT sampling (called only when traceEnabled is true) ------------------------------

    public static void onServerTickStart() {
        if (!traceEnabled) {
            return;
        }
        currentTickStartNanos = System.nanoTime();
    }

    public static void onServerTickEnd() {
        if (!traceEnabled) {
            return;
        }
        long start = currentTickStartNanos;
        if (start <= 0L) {
            return;
        }
        long elapsed = Math.max(0L, System.nanoTime() - start);
        currentTickStartNanos = 0L;
        synchronized (TRACE_LOCK) {
            TICK_DURATION_NANOS[tickSampleCursor] = elapsed;
            tickSampleCursor = (tickSampleCursor + 1) % MAX_TICK_SAMPLES;
            if (tickSampleCount < MAX_TICK_SAMPLES) {
                tickSampleCount++;
            }
        }
    }

    // --- Lightweight event recording -------------------------------------------------------------

    public static void recordAttempt() {
        ATTEMPTS.incrementAndGet();
    }

    public static void recordAccept(long gameTick, UUID casterUuid, String casterType,
                                    String canonicalSpell, String loadoutSource, String roleOrIntent,
                                    String recipient, String driver, int baseCooldown, int effectiveCooldown,
                                    long nextEligibleTick, int decisionInterval, int windupTicks,
                                    int nativeCastTime, float manaDelta, int activeLeases, int goalGeneration) {
        ACCEPTED.incrementAndGet();
        if (!traceEnabled) {
            return;
        }
        synchronized (TRACE_LOCK) {
            appendTraceLocked(new TraceEvent(
                    gameTick, "ACCEPT", casterUuid, casterType, canonicalSpell, loadoutSource,
                    roleOrIntent, recipient, driver, baseCooldown, effectiveCooldown, nextEligibleTick,
                    decisionInterval, windupTicks, nativeCastTime, "OK", manaDelta,
                    ACTIVE_SESSIONS.get(), activeLeases, goalGeneration));
            if (casterUuid != null) {
                recordAcceptTimestampLocked(casterUuid, canonicalSpell, gameTick);
            }
        }
    }

    public static void recordRefuse(long gameTick, UUID casterUuid, String casterType,
                                    String canonicalSpell, String loadoutSource, String roleOrIntent,
                                    String recipient, String driver, String reasonCode,
                                    int activeLeases, int goalGeneration) {
        REFUSED.incrementAndGet();
        String key = reasonCode == null ? "UNKNOWN" : reasonCode;
        REFUSE_BY_REASON.computeIfAbsent(key, k -> new LongAdder()).increment();
        if (!traceEnabled) {
            return;
        }
        synchronized (TRACE_LOCK) {
            appendTraceLocked(new TraceEvent(
                    gameTick, "REFUSE", casterUuid, casterType, canonicalSpell, loadoutSource,
                    roleOrIntent, recipient, driver, 0, 0, 0L, 0, 0, 0, key, 0.0F,
                    ACTIVE_SESSIONS.get(), activeLeases, goalGeneration));
        }
    }

    public static void recordSessionOpen() {
        ACTIVE_SESSIONS.incrementAndGet();
    }

    public static void recordSessionClose() {
        ACTIVE_SESSIONS.updateAndGet(v -> Math.max(0, v - 1));
    }

    public static void recordChannelPulse(long gameTick, UUID casterUuid, String casterType,
                                          String canonicalSpell, String roleOrIntent, String recipient,
                                          String driver, int activeLeases) {
        CHANNEL_PULSES.incrementAndGet();
        if (!traceEnabled) {
            return;
        }
        synchronized (TRACE_LOCK) {
            appendTraceLocked(new TraceEvent(
                    gameTick, "PULSE", casterUuid, casterType, canonicalSpell, null,
                    roleOrIntent, recipient, driver, 0, 0, 0L, 0, 0, 0, "PULSE", 0.0F,
                    ACTIVE_SESSIONS.get(), activeLeases, 0));
        }
    }

    public static void recordComplete(long gameTick, UUID casterUuid, String casterType,
                                      String canonicalSpell, String roleOrIntent, String recipient,
                                      String driver, int activeLeases) {
        COMPLETED.incrementAndGet();
        if (!traceEnabled) {
            return;
        }
        synchronized (TRACE_LOCK) {
            appendTraceLocked(new TraceEvent(
                    gameTick, "COMPLETE", casterUuid, casterType, canonicalSpell, null,
                    roleOrIntent, recipient, driver, 0, 0, 0L, 0, 0, 0, "COMPLETE", 0.0F,
                    ACTIVE_SESSIONS.get(), activeLeases, 0));
        }
    }

    public static void recordCancel(long gameTick, UUID casterUuid, String casterType,
                                    String canonicalSpell, String roleOrIntent, String recipient,
                                    String driver, String reasonCode, int activeLeases) {
        CANCELLED.incrementAndGet();
        String key = reasonCode == null ? "UNKNOWN" : reasonCode;
        CANCEL_BY_REASON.computeIfAbsent(key, k -> new LongAdder()).increment();
        if (!traceEnabled) {
            return;
        }
        synchronized (TRACE_LOCK) {
            appendTraceLocked(new TraceEvent(
                    gameTick, "CANCEL", casterUuid, casterType, canonicalSpell, null,
                    roleOrIntent, recipient, driver, 0, 0, 0L, 0, 0, 0, key, 0.0F,
                    ACTIVE_SESSIONS.get(), activeLeases, 0));
        }
    }

    public static void recordSpellException(long gameTick, UUID casterUuid, String casterType,
                                            String canonicalSpell, String stage, int activeLeases) {
        SPELL_EXCEPTIONS.incrementAndGet();
        if (canonicalSpell != null) {
            if (EXCEPTIONS_BY_SPELL.size() < 256 || EXCEPTIONS_BY_SPELL.containsKey(canonicalSpell)) {
                EXCEPTIONS_BY_SPELL.computeIfAbsent(canonicalSpell, k -> new LongAdder()).increment();
            } else {
                Iterator<String> eit = EXCEPTIONS_BY_SPELL.keySet().iterator();
                if (eit.hasNext()) {
                    eit.next();
                    eit.remove();
                }
                EXCEPTIONS_BY_SPELL.computeIfAbsent(canonicalSpell, k -> new LongAdder()).increment();
            }
        }
        if (!traceEnabled) {
            return;
        }
        synchronized (TRACE_LOCK) {
            appendTraceLocked(new TraceEvent(
                    gameTick, "EXCEPTION", casterUuid, casterType, canonicalSpell, null,
                    null, null, null, 0, 0, 0L, 0, 0, 0, stage, 0.0F,
                    ACTIVE_SESSIONS.get(), activeLeases, 0));
        }
    }

    public static void recordSpellBackoff() {
        SPELL_BACKOFFS.incrementAndGet();
    }

    public static void recordReconcile(long gameTick, UUID casterUuid, String casterType,
                                       String outcome, String reasonCode, int goalGeneration, int activeLeases) {
        RECONCILES.incrementAndGet();
        String key = outcome == null ? "UNKNOWN" : outcome;
        RECONCILE_BY_OUTCOME.computeIfAbsent(key, k -> new LongAdder()).increment();
        if (!traceEnabled) {
            return;
        }
        synchronized (TRACE_LOCK) {
            appendTraceLocked(new TraceEvent(
                    gameTick, "RECONCILE", casterUuid, casterType, null, null,
                    null, null, null, 0, 0, 0L, 0, 0, 0,
                    key + ":" + (reasonCode == null ? "" : reasonCode), 0.0F,
                    ACTIVE_SESSIONS.get(), activeLeases, goalGeneration));
        }
    }

    public static void recordLineOfFireScan(boolean overflowed) {
        LINE_OF_FIRE_SCANS.incrementAndGet();
        if (overflowed) {
            LINE_OF_FIRE_OVERFLOWS.incrementAndGet();
        }
    }

    public static void recordSupportAreaScan() {
        SUPPORT_AREA_SCANS.incrementAndGet();
    }

    public static void recordEconomySnapshot(boolean markedDirty) {
        ECONOMY_SNAPSHOTS.incrementAndGet();
        if (markedDirty) {
            ECONOMY_DIRTY_WRITES.incrementAndGet();
        }
    }

    public static void recordLivingTickGoalScan() {
        LIVING_TICK_GOAL_SCANS.incrementAndGet();
    }

    // --- Internal trace helpers ------------------------------------------------------------------

    private static void appendTraceLocked(TraceEvent event) {
        if (TRACE_RING.size() >= MAX_TRACE_EVENTS) {
            TRACE_RING.pollFirst();
        }
        TRACE_RING.addLast(event);
    }

    private static void recordAcceptTimestampLocked(UUID casterUuid, String canonicalSpell, long gameTick) {
        if (CASTER_ACCEPT_TICKS.size() >= MAX_TRACKED_CASTERS && !CASTER_ACCEPT_TICKS.containsKey(casterUuid)) {
            Iterator<UUID> cit = CASTER_ACCEPT_TICKS.keySet().iterator();
            if (cit.hasNext()) {
                UUID evicted = cit.next();
                cit.remove();
                CASTER_ACCEPT_COUNTS.remove(evicted);
            }
        }
        int count = CASTER_ACCEPT_COUNTS.getOrDefault(casterUuid, 0);
        long[] arr = CASTER_ACCEPT_TICKS.computeIfAbsent(casterUuid, k -> new long[MAX_TIMESTAMPS_PER_KEY]);
        arr[count % MAX_TIMESTAMPS_PER_KEY] = gameTick;
        CASTER_ACCEPT_COUNTS.put(casterUuid, count + 1);
        if (canonicalSpell != null) {
            String key = casterUuid + "|" + canonicalSpell;
            if (SPELL_ACCEPT_TICKS.size() >= MAX_TRACKED_CASTERS * 16 && !SPELL_ACCEPT_TICKS.containsKey(key)) {
                Iterator<String> sit = SPELL_ACCEPT_TICKS.keySet().iterator();
                if (sit.hasNext()) {
                    String evicted = sit.next();
                    sit.remove();
                    SPELL_ACCEPT_COUNTS.remove(evicted);
                }
            }
            int scount = SPELL_ACCEPT_COUNTS.getOrDefault(key, 0);
            long[] sarr = SPELL_ACCEPT_TICKS.computeIfAbsent(key, k -> new long[MAX_TIMESTAMPS_PER_KEY]);
            sarr[scount % MAX_TIMESTAMPS_PER_KEY] = gameTick;
            SPELL_ACCEPT_COUNTS.put(key, scount + 1);
        }
    }

    /** Evict per-caster cadence state on entity unload or death so active casters are never starved. */
    public static void forgetCaster(UUID casterUuid) {
        if (casterUuid == null || !traceEnabled) {
            return;
        }
        synchronized (TRACE_LOCK) {
            CASTER_ACCEPT_TICKS.remove(casterUuid);
            CASTER_ACCEPT_COUNTS.remove(casterUuid);
            String prefix = casterUuid + "|";
            SPELL_ACCEPT_TICKS.keySet().removeIf(k -> {
                if (k.startsWith(prefix)) {
                    SPELL_ACCEPT_COUNTS.remove(k);
                    return true;
                }
                return false;
            });
        }
    }

    // --- Readouts --------------------------------------------------------------------------------

    public static CounterSnapshot snapshot() {
        return new CounterSnapshot(
                ATTEMPTS.get(),
                ACCEPTED.get(),
                REFUSED.get(),
                COMPLETED.get(),
                CANCELLED.get(),
                CHANNEL_PULSES.get(),
                SPELL_EXCEPTIONS.get(),
                SPELL_BACKOFFS.get(),
                RECONCILES.get(),
                LINE_OF_FIRE_SCANS.get(),
                LINE_OF_FIRE_OVERFLOWS.get(),
                SUPPORT_AREA_SCANS.get(),
                ECONOMY_SNAPSHOTS.get(),
                ECONOMY_DIRTY_WRITES.get(),
                LIVING_TICK_GOAL_SCANS.get(),
                ACTIVE_SESSIONS.get());
    }

    public static Map<String, Long> refuseCountsByReason() {
        return copyAdderMap(REFUSE_BY_REASON);
    }

    public static Map<String, Long> cancelCountsByReason() {
        return copyAdderMap(CANCEL_BY_REASON);
    }

    public static Map<String, Long> reconcileCountsByOutcome() {
        return copyAdderMap(RECONCILE_BY_OUTCOME);
    }

    public static Map<String, Long> exceptionCountsBySpell() {
        return copyAdderMap(EXCEPTIONS_BY_SPELL);
    }

    public static List<TraceEvent> recentTraces(int maxCount) {
        synchronized (TRACE_LOCK) {
            if (TRACE_RING.isEmpty() || maxCount <= 0) {
                return List.of();
            }
            List<TraceEvent> all = new ArrayList<>(TRACE_RING);
            if (all.size() <= maxCount) {
                return List.copyOf(all);
            }
            return List.copyOf(all.subList(all.size() - maxCount, all.size()));
        }
    }

    public static MsptStats msptStats() {
        long[] copy;
        synchronized (TRACE_LOCK) {
            if (tickSampleCount == 0) {
                return MsptStats.EMPTY;
            }
            copy = Arrays.copyOf(TICK_DURATION_NANOS, tickSampleCount);
        }
        Arrays.sort(copy);
        long sum = 0L;
        for (long v : copy) {
            sum += v;
        }
        double meanMs = (sum / (double) copy.length) / 1_000_000.0;
        double p50Ms = percentile(copy, 0.50) / 1_000_000.0;
        double p95Ms = percentile(copy, 0.95) / 1_000_000.0;
        double p99Ms = percentile(copy, 0.99) / 1_000_000.0;
        double maxMs = copy[copy.length - 1] / 1_000_000.0;
        return new MsptStats(copy.length, meanMs, p50Ms, p95Ms, p99Ms, maxMs);
    }

    public static CadenceStats casterCadence(UUID casterUuid) {
        synchronized (TRACE_LOCK) {
            Integer count = CASTER_ACCEPT_COUNTS.get(casterUuid);
            long[] arr = CASTER_ACCEPT_TICKS.get(casterUuid);
            if (count == null || arr == null || count <= 0) {
                return CadenceStats.EMPTY;
            }
            return computeCadence(arr, count);
        }
    }

    public static Map<String, CadenceStats> perSpellCadence(UUID casterUuid) {
        String prefix = casterUuid + "|";
        Map<String, CadenceStats> out = new LinkedHashMap<>();
        synchronized (TRACE_LOCK) {
            for (Map.Entry<String, Integer> e : SPELL_ACCEPT_COUNTS.entrySet()) {
                if (e.getKey().startsWith(prefix)) {
                    String spell = e.getKey().substring(prefix.length());
                    long[] arr = SPELL_ACCEPT_TICKS.get(e.getKey());
                    if (arr != null && e.getValue() > 0) {
                        out.put(spell, computeCadence(arr, e.getValue()));
                    }
                }
            }
        }
        return out;
    }

    private static CadenceStats computeCadence(long[] ring, int totalCount) {
        int n = Math.min(totalCount, MAX_TIMESTAMPS_PER_KEY);
        if (n <= 1) {
            return new CadenceStats(totalCount, -1L, -1.0);
        }
        long[] ordered = new long[n];
        int start = totalCount > MAX_TIMESTAMPS_PER_KEY ? (totalCount % MAX_TIMESTAMPS_PER_KEY) : 0;
        for (int i = 0; i < n; i++) {
            ordered[i] = ring[(start + i) % MAX_TIMESTAMPS_PER_KEY];
        }
        long minDelta = Long.MAX_VALUE;
        long sumDelta = 0L;
        int intervals = 0;
        for (int i = 1; i < n; i++) {
            long d = ordered[i] - ordered[i - 1];
            if (d >= 0L) {
                minDelta = Math.min(minDelta, d);
                sumDelta += d;
                intervals++;
            }
        }
        if (intervals == 0) {
            return new CadenceStats(totalCount, -1L, -1.0);
        }
        return new CadenceStats(totalCount, minDelta, sumDelta / (double) intervals);
    }

    private static long percentile(long[] sorted, double p) {
        if (sorted.length == 0) return 0L;
        int idx = Math.min(sorted.length - 1, Math.max(0, (int) Math.ceil(p * sorted.length) - 1));
        return sorted[idx];
    }

    private static Map<String, Long> copyAdderMap(Map<String, LongAdder> src) {
        Map<String, Long> out = new LinkedHashMap<>();
        src.forEach((k, v) -> out.put(k, v.sum()));
        return out;
    }
}
