package com.otectus.magicnpcs.compat.activities;

import com.otectus.magicnpcs.MagicNpcs;
import com.otectus.magicnpcs.compat.BridgeStatus;
import com.otectus.magicnpcs.config.MagicNpcsConfig;
import com.otectus.magicnpcs.core.caster.ActionLease;
import com.otectus.magicnpcs.core.runtime.ServerContext;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraftforge.fml.ModList;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Isolated P1 external schedule provider bridge for MCA: Activities (0.1.0+, modId
 * {@code mcaactivities}) (§9 R14, C03).
 *
 * <p>Registers one deduplicated {@code ExternalScheduleProvider} once the Activities backend is
 * available (in {@code FMLLoadCompleteEvent} or {@code ServerStartingEvent}, avoiding the parallel
 * {@code FMLCommonSetupEvent} race). Returns {@code Optional.of("message.magicnpcs.busy.training")}
 * only while the resident holds an active field care or instruction lease, with zero side effects.
 */
public final class ActivitiesBridge {

    public static final String MOD_ID = "mcaactivities";
    private static final String API_CLASS = "dev.otectus.mcaactivities.api.McaActivitiesApi";
    private static final String BACKEND_CLASS = "dev.otectus.mcaactivities.api.McaActivitiesApi$Backend";
    private static final String PROVIDER_CLASS = "dev.otectus.mcaactivities.api.McaActivitiesApi$ExternalScheduleProvider";
    private static final String BUSY_KEY = "message.magicnpcs.busy.training";

    private static final AtomicBoolean PROVIDER_REGISTERED = new AtomicBoolean(false);
    private static Binding cachedBinding;

    public record Binding(
            boolean operational,
            String failureReason,
            Class<?> providerInterface,
            MethodHandle mhIsAvailable,
            MethodHandle mhGet,
            MethodHandle mhRegisterExternalScheduleProvider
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
                            null, null, null, null);
                }
                return new Binding(true, "", provider,
                        lookup.unreflect(mAvail), lookup.unreflect(mGet), lookup.unreflect(mReg));
            } catch (Throwable t) {
                return new Binding(false, t.getClass().getSimpleName() + ": " + t.getMessage(),
                        null, null, null, null);
            }
        }
    }

    private ActivitiesBridge() {}

    public static void init() {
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

    private static Optional<String> queryBusyReason(Object entityObj) {
        if (!MagicNpcsConfig.integrationActivitiesEnabled() || !(entityObj instanceof LivingEntity living)) {
            return Optional.empty();
        }
        ServerContext ctx = ServerContext.current();
        if (ctx == null) {
            return Optional.empty();
        }
        long now = ctx.overworldGameTime();
        boolean busy = ctx.leases().isBusyWith(living.getUUID(), now,
                ActionLease.OwnerKind.FIELD_CARE,
                ActionLease.OwnerKind.INSTRUCTION_TEACHER,
                ActionLease.OwnerKind.INSTRUCTION_PUPIL);
        return busy ? Optional.of(BUSY_KEY) : Optional.empty();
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
                    ver, Set.of("external_schedule_provider"),
                    PROVIDER_REGISTERED.get() ? "" : "awaiting backend availability"));
        }
    }
}
