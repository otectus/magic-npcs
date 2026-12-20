package com.otectus.magicnpcs.core.caster;

import java.util.Locale;

/**
 * Semantic cast intent and recipient family (R04, R05, R09).
 *
 * <p>JSON values match §11: {@code enemy}, {@code self}, {@code ally}, {@code self_area}.
 */
public enum CastIntent {
    /** Offensive cast directed at a hostile enemy. */
    ATTACK("enemy"),
    /** Beneficial self-only cast targeting the caster itself (public events keep null target). */
    SELF("self"),
    /** Beneficial single-ally cast targeting one verified eligible ally. */
    ALLY("ally"),
    /** Beneficial self-centered area cast requiring verified occupant clearance. */
    SELF_AREA("self_area");

    private final String jsonValue;

    CastIntent(String jsonValue) {
        this.jsonValue = jsonValue;
    }

    public String jsonValue() {
        return jsonValue;
    }

    public boolean isSupport() {
        return this != ATTACK;
    }

    public boolean isBeneficialAlly() {
        return this == ALLY;
    }

    /** Parse a JSON recipient string ({@code enemy|self|ally|self_area}). */
    public static CastIntent parse(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("recipient must be one of: enemy, self, ally, self_area");
        }
        String norm = raw.trim().toLowerCase(Locale.ROOT);
        for (CastIntent intent : values()) {
            if (intent.jsonValue.equals(norm) || intent.name().equalsIgnoreCase(norm)) {
                return intent;
            }
        }
        throw new IllegalArgumentException(
                "recipient must be 'enemy', 'self', 'ally', or 'self_area', got '" + raw + "'");
    }
}
