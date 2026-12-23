package com.otectus.magicnpcs.compat.activities;

import com.otectus.magicnpcs.MagicNpcs;
import com.otectus.magicnpcs.compat.BridgeStatus;
import com.otectus.magicnpcs.config.MagicNpcsConfig;
import com.otectus.magicnpcs.core.assignment.HostPolicyHooks;
import com.otectus.magicnpcs.core.caster.ActionLease;
import com.otectus.magicnpcs.core.caster.ManagedCasterState;
import com.otectus.magicnpcs.core.caster.NpcActivityMarkers;
import com.otectus.magicnpcs.core.runtime.ServerContext;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraftforge.fml.ModList;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Isolated P1 mutual schedule &amp; activity bridge for MCA: Activities (0.1.0+, modId
 * {@code mcaactivities}) (§9 R14, C03, SE-011, XM-007).
 *
 * <p>Bidirectional coordination:
 * <ul>
 *   <li><b>Outbound:</b> registers one deduplicated {@code ExternalScheduleProvider} once the
 *       Activities backend is available (in {@code FMLLoadCompleteEvent} or
 *       {@code ServerAboutToStartEvent}), reporting busy while the resident holds an active
 *       casting, field care, or instruction lease or is channelling. Alongside the provider,
 *       {@link NpcActivityMarkers} publishes {@code magicnpcs:busy} and {@code magicnpcs:casting}
 *       in {@code PersistentData} for zero-dependency sibling checks.</li>
 *   <li><b>Inbound:</b> checks both {@code mcaactivities:active} in {@code PersistentData} and
 *       {@code McaActivitiesApi.isEntityInActivity(UUID)} via {@link HostPolicyHooks.ActivitiesHook}
 *       so Magic NPCs training and calm support yield cleanly to active Activities sessions without
 *       blocking emergency combat defense or fire self-extinguish.</li>
 * </ul>
 */
public final class ActivitiesBridge {

    public static final String MOD_ID = "mcaactivities";
    private static final String API_CLASS = "dev.otectus.mcaactivities.api.McaActivitiesApi";
    private static final String BACKEND_CLASS = "dev.otectus.mcaactivities.api.McaActivitiesApi$Backend";
    private static final String PROVIDER_CLASS = "dev.otectus.mcaactivities.api.McaActivitiesApi$ExternalScheduleProvider";
    private static final String BUSY_KEY = "message.magicnpcs.busy.training";
    private static final String BUSY_CASTING_KEY = "message.magicnpcs.busy.casting";

    private static final AtomicBoolean PROVIDER_REGISTERED = new AtomicBoolean(false);
    private static final AtomicBoolean QUERY_ERROR_LOGGED = new AtomicBoolean(false);
    private static Binding cachedBinding;

    public record Binding(
            boolean operational,
            String failureReason,
            Class<?> providerInterface,
            MethodHandle mhIsAvailable,
            MethodHandle mhGet,
            MethodHandle mhRegisterExternalScheduleProvider,
            MethodHandle mhIsEntityInActivity
    ) {
        public static Binding probe(ClassLoader loader) {
            try {
                Class<?> api = Class.forName(API_CLASS, false, loader);
                Class<?> backend = Class.forName(BACKEND_CLASS, false, loader);
                Class<?> provider = Class.forName(PROVIDER_CLASS, false, loader);
                MethodHandles.Lookup lookup = MethodHandles.publicLookup();
                Method mAvail = api.getMethod("isAvailable");
                Method mGet = api.getMethod("get");
                Method mReg = backend.getMethod("registerExternalScheduleProvider", provider);
                // Verify exact provider method signature too!
                Method mBusy = provider.getMethod("currentBusyReason", ServerLevel.class, LivingEntity.class);
                if (mAvail.getReturnType() != boolean.class
                        || !backend.isAssignableFrom(mGet.getReturnType())
                        || mBusy.getReturnType() != Optional.class) {
                    return new Binding(false, "unexpected McaActivitiesApi signatures",
                            null, null, null, null, null);
                }
                // Mutual inbound query (present in 0.1.0+; tolerated as null if an older build lacks it).
                MethodHandle mhInActivity = null;
                try {
                    Method mInActivity = api.getMethod("isEntityInActivity", UUID.class);
                    if (mInActivity.getReturnType() == boolean.class) {
                        mhInActivity = lookup.unreflect(mInActivity);
                    }
                } catch (NoSuchMethodException ignored) {
                    // PersistentData marker mcaactivities:active still handles inbound checks.
                }
                return new Binding(true, "", provider,
                        lookup.unreflect(mAvail), lookup.unreflect(mGet), lookup.unreflect(mReg), mhInActivity);
            } catch (Throwable t) {
                return new Binding(false, t.getClass().getSimpleName() + ": " + t.getMessage(),
                        null, null, null, null, null);
            }
        }
    }

    private ActivitiesBridge() {}

    public static void init() {
        HostPolicyHooks.setActivitiesHook(ActivitiesBridge::isEntityInActivity);
        if (!ModList.get().isLoaded(MOD_ID)) {
            BridgeStatus.register(new BridgeStatus(
                    MOD_ID, "MCA: Activities", BridgeStatus.State.ABSENT, "", Set.of(), ""));
            return;
        }
        String ver = ModList.get().getModContainerById(MOD_ID)
                .map(c -> c.getModInfo().getVersion().toString()).orElse("unknown");
        cachedBinding = Binding.probe(MagicNpcs.class.getClassLoader());
        if (!cachedBinding.operational()) {
            BridgeStatus.register(new BridgeStatus(
                    MOD_ID, "MCA: Activities", BridgeStatus.State.UNSUPPORTED, ver, Set.of(),
                    cachedBinding.failureReason()));
            MagicNpcs.LOGGER.warn("[magicnpcs] {} {} installed but API probe failed ({}).",
                    MOD_ID, ver, cachedBinding.failureReason());
            return;
        }
        refreshStatus(ver);
    }

    /** Called on FMLLoadCompleteEvent and ServerAboutToStartEvent (idempotent, deduplicated once). */
    public static void tryRegisterProvider() {
        if (cachedBinding == null || !cachedBinding.operational() || PROVIDER_REGISTERED.get()) {
            return;
        }
        try {
            if (!(boolean) cachedBinding.mhIsAvailable().invoke()) {
                return;
            }
            if (!PROVIDER_REGISTERED.compareAndSet(false, true)) {
                return;
            }
            Object backend = cachedBinding.mhGet().invoke();
            Object proxy = Proxy.newProxyInstance(
                    cachedBinding.providerInterface().getClassLoader(),
                    new Class<?>[]{cachedBinding.providerInterface()},
                    (p, method, args) -> {
                        if ("currentBusyReason".equals(method.getName()) && args != null && args.length == 2) {
                            return queryBusyReason(args[1]);
                        }
                        if ("toString".equals(method.getName())) return "MagicNpcsExternalScheduleProvider";
                        if ("hashCode".equals(method.getName())) return System.identityHashCode(p);
                        if ("equals".equals(method.getName())) return p == args[0];
                        return Optional.empty();
                    });
            cachedBinding.mhRegisterExternalScheduleProvider().invoke(backend, proxy);
            String ver = ModList.get().getModContainerById(MOD_ID)
                    .map(c -> c.getModInfo().getVersion().toString()).orElse("unknown");
            refreshStatus(ver);
            MagicNpcs.LOGGER.info("[magicnpcs] Registered ExternalScheduleProvider with MCA: Activities {}.", ver);
        } catch (Throwable t) {
            PROVIDER_REGISTERED.set(false);
            MagicNpcs.LOGGER.warn("[magicnpcs] Failed to register MCA: Activities schedule provider: {}", t.toString());
        }
    }

    /**
     * Inbound check: true if {@code entity} is currently participating in an MCA: Activities
     * session via either the shared {@code mcaactivities:active} {@code PersistentData} marker or
     * {@code McaActivitiesApi.isEntityInActivity(UUID)}. Never allocates {@code ForgeData}.
     */
    public static boolean isEntityInActivity(LivingEntity entity) {
        return isEntityInActivity(cachedBinding, entity);
    }

    static boolean isEntityInActivity(Binding binding, LivingEntity entity) {
        if (entity == null || !MagicNpcsConfig.integrationActivitiesEnabled()) {
            return false;
        }
        if (NpcActivityMarkers.isInMcaActivity(entity)) {
            return true;
        }
        return isEntityInActivityViaApi(binding, entity.getUUID());
    }

    static boolean isEntityInActivityViaApi(Binding binding, UUID entityId) {
        if (binding == null || !binding.operational() || binding.mhIsEntityInActivity() == null || entityId == null) {
            return false;
        }
        try {
            return (boolean) binding.mhIsEntityInActivity().invoke(entityId);
        } catch (Throwable t) {
            if (QUERY_ERROR_LOGGED.compareAndSet(false, true)) {
                MagicNpcs.LOGGER.warn("[magicnpcs] MCA: Activities isEntityInActivity check failed: {}", t.toString());
            }
            return false;
        }
    }

    private static Optional<String> queryBusyReason(Object entityObj) {
        if (!MagicNpcsConfig.integrationActivitiesEnabled() || !(entityObj instanceof LivingEntity living)) {
            return Optional.empty();
        }
        if (NpcActivityMarkers.isCasting(living)) {
            return Optional.of(BUSY_CASTING_KEY);
        }
        if (living instanceof Mob mob) {
            ManagedCasterState st = ManagedCasterState.peek(mob);
            if (st != null && st.channelling()) {
                return Optional.of(BUSY_CASTING_KEY);
            }
        }
        ServerContext ctx = ServerContext.current();
        if (ctx != null) {
            long now = ctx.overworldGameTime();
            if (ctx.leases().isBusyWith(living.getUUID(), now,
                    ActionLease.OwnerKind.AI_CAST,
                    ActionLease.OwnerKind.DETACHED_CAST)) {
                return Optional.of(BUSY_CASTING_KEY);
            }
            if (ctx.leases().isBusyWith(living.getUUID(), now,
                    ActionLease.OwnerKind.FIELD_CARE,
                    ActionLease.OwnerKind.INSTRUCTION_TEACHER,
                    ActionLease.OwnerKind.INSTRUCTION_PUPIL)) {
                return Optional.of(BUSY_KEY);
            }
        }
        if (NpcActivityMarkers.isBusy(living)) {
            return Optional.of(BUSY_KEY);
        }
        return Optional.empty();
    }

    public static void refreshStatus() {
        if (!ModList.get().isLoaded(MOD_ID) || cachedBinding == null || !cachedBinding.operational()) return;
        String ver = ModList.get().getModContainerById(MOD_ID)
                .map(c -> c.getModInfo().getVersion().toString()).orElse("unknown");
        refreshStatus(ver);
    }

    private static void refreshStatus(String ver) {
        if (!MagicNpcsConfig.integrationActivitiesEnabled()) {
            BridgeStatus.register(new BridgeStatus(
                    MOD_ID, "MCA: Activities", BridgeStatus.State.DISABLED, ver, Set.of(),
                    "integration.activities is false"));
        } else {
            BridgeStatus.register(new BridgeStatus(
                    MOD_ID, "MCA: Activities",
                    PROVIDER_REGISTERED.get() ? BridgeStatus.State.ACTIVE : BridgeStatus.State.DEGRADED,
                    ver, Set.of("external_schedule_provider", "activity_busy_check", "persistent_markers"),
                    PROVIDER_REGISTERED.get() ? "" : "awaiting backend availability"));
        }
    }
}
