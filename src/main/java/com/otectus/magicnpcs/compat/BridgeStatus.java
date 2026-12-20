package com.otectus.magicnpcs.compat;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Neutral health/capability summary for every optional mod bridge (R16).
 *
 * <p>No optional mod types may appear here. Diagnostics, {@code /magicnpcs config},
 * {@code /magicnpcs training stats}, and safety quarantine policies read these statuses uniformly.
 */
public record BridgeStatus(
        String modId,
        String displayName,
        State state,
        String detectedVersion,
        Set<String> capabilities,
        String refusalReason
) {

    public enum State {
        /** Mod is not installed. Contributes no data and no permissions. */
        ABSENT,
        /** Mod is installed, but its integration switch is explicitly turned off. */
        DISABLED,
        /** Mod is installed, probed cleanly, and operating at full capability. */
        ACTIVE,
        /** Mod is installed and partially active with a named degraded capability. */
        DEGRADED,
        /** Mod is installed at an unsupported build or failed a mandatory safety/identity probe. */
        UNSUPPORTED,
        /** Bridge encountered a runtime linkage or initialization error and was quarantined. */
        ERROR
    }

    public BridgeStatus {
        capabilities = capabilities == null ? Set.of() : Set.copyOf(capabilities);
    }

    public boolean isOperational() {
        return state == State.ACTIVE || state == State.DEGRADED;
    }

    /** True when the mod is installed on the classpath but its bridge cannot safely read it. */
    public boolean isQuarantined() {
        return state == State.UNSUPPORTED || state == State.ERROR;
    }

    public String describe() {
        StringBuilder sb = new StringBuilder(displayName)
                .append(" [").append(state.name().toLowerCase(java.util.Locale.ROOT)).append("]");
        if (detectedVersion != null && !detectedVersion.isBlank()) {
            sb.append(" v").append(detectedVersion);
        }
        if (refusalReason != null && !refusalReason.isBlank()) {
            sb.append(" — ").append(refusalReason);
        }
        return sb.toString();
    }

    // --- Process-wide status registry (updated during mod setup and probes) ----------------------

    private static final Map<String, BridgeStatus> REGISTRY =
            Collections.synchronizedMap(new LinkedHashMap<>());

    public static void register(BridgeStatus status) {
        if (status != null && status.modId() != null) {
            REGISTRY.put(status.modId(), status);
        }
    }

    public static BridgeStatus get(String modId) {
        return REGISTRY.get(modId);
    }

    public static Map<String, BridgeStatus> all() {
        synchronized (REGISTRY) {
            return Map.copyOf(new LinkedHashMap<>(REGISTRY));
        }
    }

    public static void clearForTest() {
        REGISTRY.clear();
    }
}
