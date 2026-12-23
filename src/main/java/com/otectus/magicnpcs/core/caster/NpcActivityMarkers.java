package com.otectus.magicnpcs.core.caster;

import com.otectus.magicnpcs.core.SchoolData;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.Entity;

/**
 * Lightweight zero-dependency {@code PersistentData} activity markers for cross-mod coordination
 * with MCA: Activities and sibling MCA add-ons (SE-011 / XM-007).
 *
 * <p>Published markers:
 * <ul>
 *   <li>{@value #KEY_BUSY} — {@code true} while this entity holds an active Magic NPCs action lease
 *       (spell cast, field care, or timed instruction) or is channelling a spell;</li>
 *   <li>{@value #KEY_CASTING} — {@code true} while this entity is actively winding up or channelling
 *       a spell.</li>
 * </ul>
 *
 * <p>Consumed marker:
 * <ul>
 *   <li>{@value #KEY_MCA_ACTIVITIES_ACTIVE} — {@code true} while {@code mcaactivities} owns an
 *       active social/recreation session for this entity.</li>
 * </ul>
 *
 * <p><b>No-allocate invariant (backlog B1 / A20):</b> all read methods and all {@code false}/clear
 * operations inspect {@link SchoolData#peekPersistentData(Entity)} and never allocate
 * {@code ForgeData} on untouched entities.
 */
public final class NpcActivityMarkers {

    public static final String KEY_BUSY = "magicnpcs:busy";
    public static final String KEY_CASTING = "magicnpcs:casting";
    public static final String KEY_MCA_ACTIVITIES_ACTIVE = "mcaactivities:active";

    private NpcActivityMarkers() {}

    public static boolean isInMcaActivity(Entity entity) {
        return isInMcaActivity(SchoolData.peekPersistentData(entity));
    }

    public static boolean isInMcaActivity(CompoundTag persistentData) {
        return persistentData != null && persistentData.getBoolean(KEY_MCA_ACTIVITIES_ACTIVE);
    }

    public static boolean isBusy(Entity entity) {
        return isBusy(SchoolData.peekPersistentData(entity));
    }

    public static boolean isBusy(CompoundTag persistentData) {
        return persistentData != null && persistentData.getBoolean(KEY_BUSY);
    }

    public static boolean isCasting(Entity entity) {
        return isCasting(SchoolData.peekPersistentData(entity));
    }

    public static boolean isCasting(CompoundTag persistentData) {
        return persistentData != null && persistentData.getBoolean(KEY_CASTING);
    }

    public static void setBusy(Entity entity, boolean busy) {
        if (entity == null) {
            return;
        }
        if (busy) {
            setBusy(entity.getPersistentData(), true);
        } else {
            CompoundTag existing = SchoolData.peekPersistentData(entity);
            if (existing != null) {
                setBusy(existing, false);
            }
        }
    }

    public static void setBusy(CompoundTag persistentData, boolean busy) {
        if (persistentData == null) {
            return;
        }
        if (busy) {
            persistentData.putBoolean(KEY_BUSY, true);
        } else {
            persistentData.remove(KEY_BUSY);
        }
    }

    public static void setCasting(Entity entity, boolean casting) {
        if (entity == null) {
            return;
        }
        if (casting) {
            setCasting(entity.getPersistentData(), true);
        } else {
            CompoundTag existing = SchoolData.peekPersistentData(entity);
            if (existing != null) {
                setCasting(existing, false);
            }
        }
    }

    public static void setCasting(CompoundTag persistentData, boolean casting) {
        if (persistentData == null) {
            return;
        }
        if (casting) {
            persistentData.putBoolean(KEY_CASTING, true);
        } else {
            persistentData.remove(KEY_CASTING);
        }
    }

    /**
     * Clear both Magic NPCs transient markers ({@value #KEY_BUSY} and {@value #KEY_CASTING})
     * without touching foreign markers (such as {@value #KEY_MCA_ACTIVITIES_ACTIVE}) and without
     * allocating {@code ForgeData} on untouched entities.
     */
    public static void clearAll(Entity entity) {
        if (entity == null) {
            return;
        }
        CompoundTag existing = SchoolData.peekPersistentData(entity);
        if (existing != null) {
            clearAll(existing);
        }
    }

    public static void clearAll(CompoundTag persistentData) {
        if (persistentData == null) {
            return;
        }
        persistentData.remove(KEY_BUSY);
        persistentData.remove(KEY_CASTING);
    }
}
