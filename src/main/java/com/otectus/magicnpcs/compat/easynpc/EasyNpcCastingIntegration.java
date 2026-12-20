package com.otectus.magicnpcs.compat.easynpc;

import com.otectus.magicnpcs.MagicNpcs;
import com.otectus.magicnpcs.config.MagicNpcsConfig;
import com.otectus.magicnpcs.core.caster.CasterGoalListeners;
import de.markusbordihn.easynpc.api.action.ActionRegistry;
import de.markusbordihn.easynpc.api.event.EasyNPCEventRegistry;
import de.markusbordihn.easynpc.data.objective.ObjectiveRegistry;

/**
 * The half of the Easy NPC integration that needs Iron's Spellbooks as well as Easy NPC — the casting
 * objective, the {@code magicnpcs:cast} action, the spell-state dialog conditions, and the listeners
 * that keep them in step with the reconciler.
 *
 * <p>Split from {@link EasyNpcIntegration} because the two have different preconditions. The adapter
 * is about who an NPC may point a spell at and where it may stand, and must be registered whenever
 * Easy NPC is present — those rules protect owners and factions even when nothing can cast. Everything
 * here reaches into {@code integration.irons} and therefore classloads Iron's, so it is referenced
 * only behind {@code IronsCompat.isLoaded()}.
 */
final class EasyNpcCastingIntegration {

    private static EasyNpcStateListener stateListener;

    private EasyNpcCastingIntegration() {}

    /**
     * One-time registration into Easy NPC's static registries, at mod construction.
     *
     * <p>Reads no config. {@code easynpc.useObjective} is a per-world SERVER setting, and a SERVER
     * spec is not loaded until a world is: through 0.9.1 this method read it here, which throws
     * {@code IllegalStateException} in a development runtime (so no dev run with Easy NPC could even
     * start) and silently reads the default in production. The objective is therefore always
     * registered, and {@link EasyNpcSpellObjective#createGoal} consults the setting when Easy NPC
     * actually asks for a goal.
     */
    static void init() {
        ObjectiveRegistry.register(EasyNpcSpellObjective.ID, new EasyNpcSpellObjective());
        // Easy NPC caches the Goal object its factory returned; without this the cache would
        // outlive the goal on any loadout change. See CasterGoalListeners.
        CasterGoalListeners.register(EasyNpcSpellObjective::onCastingGoalChanged);
        ActionRegistry.register(EasyNpcCastAction.ID, new EasyNpcCastAction());
        EasyNpcConditions.register();

        MagicNpcs.LOGGER.info("Easy NPC casting hooks registered: objective {} (honours "
                        + "easynpc.useObjective per world), action {}, dialog conditions {}, {}, {}.",
                EasyNpcSpellObjective.ID, EasyNpcCastAction.ID, EasyNpcConditions.HAS_SCHOOL,
                EasyNpcConditions.CAN_CAST, EasyNpcConditions.HAS_MANA);
    }

    /**
     * Attach the server-lifetime listener for a server that is starting. Idempotent.
     *
     * <p>Paired with {@link #shutdown()}: through 0.9.1 the listener was registered once at mod
     * construction and removed when the first server stopped, so the second world opened in the same
     * client session had no state listener at all (roadmap MN-010).
     */
    static void activate() {
        if (stateListener != null) {
            return;
        }
        stateListener = new EasyNpcStateListener();
        EasyNPCEventRegistry.registerStateEventListener(stateListener);
    }

    /** @return whether the server-lifetime listener is attached, for the lifecycle GameTest. */
    static boolean active() {
        return stateListener != null;
    }

    /**
     * Unhook from Easy NPC's event registry when the server stops.
     *
     * <p>The registry holds listeners in a static list for the lifetime of the JVM. In a single-player
     * session the client outlives the integrated server, so a listener left behind would survive into
     * the next world with stale expectations — and every subsequent world load would add another copy.
     */
    static void shutdown() {
        if (stateListener != null) {
            EasyNPCEventRegistry.unregisterStateEventListener(stateListener);
            stateListener = null;
        }
    }
}
