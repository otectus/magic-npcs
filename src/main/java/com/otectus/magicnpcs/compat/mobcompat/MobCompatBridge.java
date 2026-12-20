package com.otectus.magicnpcs.compat.mobcompat;

import com.otectus.magicnpcs.MagicNpcs;
import com.otectus.magicnpcs.compat.BridgeStatus;
import com.otectus.magicnpcs.config.MagicNpcsConfig;
import com.otectus.magicnpcs.core.assignment.HostPolicyHooks;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.fml.ModList;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Method;
import java.util.Set;

/**
 * Isolated P0 safety bridge for MCA: Mob Compatibility (0.4.3+1.20.1, modId {@code mcamobcompat})
 * (§9 R14).
 *
 * <p>Prevents double-casting on social proxies and protects surrendered truce holders. When
 * {@code mcamobcompat} is installed but unreadable, sets {@link #isQuarantined()} true so MCA
 * actors are quarantined rather than silently allowing unsafe targeting.
 */
public final class MobCompatBridge implements HostPolicyHooks.MobCompatHook {

    public static final String MOD_ID = "mcamobcompat";
    private static final String API_CLASS = "dev.otectus.mcamobcompat.api.MobCompatibilityAPI";

    public record Binding(
            boolean operational,
            String failureReason,
            MethodHandle mhIsProxy,
            MethodHandle mhIsSurrendered,
            MethodHandle mhIsCalmlySurrendered,
            MethodHandle mhIsRetaliating,
            MethodHandle mhIsRedeemedCharacter
    ) {
        public static Binding probe(ClassLoader loader) {
            try {
                Class<?> api = Class.forName(API_CLASS, false, loader);
                MethodHandles.Lookup lookup = MethodHandles.publicLookup();
                return new Binding(true, "",
                        bind(lookup, api, "isProxy"),
                        bind(lookup, api, "isSurrendered"),
                        bind(lookup, api, "isCalmlySurrendered"),
                        bind(lookup, api, "isRetaliating"),
                        bind(lookup, api, "isRedeemedCharacter"));
            } catch (Throwable t) {
                return new Binding(false, t.getClass().getSimpleName() + ": " + t.getMessage(),
                        null, null, null, null, null);
            }
        }

        private static MethodHandle bind(MethodHandles.Lookup lookup, Class<?> api, String name) throws Exception {
            Method m = api.getMethod(name, Entity.class);
            if (m.getReturnType() != boolean.class) {
                throw new NoSuchMethodException(api.getName() + "#" + name + " return type != boolean");
            }
            return lookup.unreflect(m);
        }
    }

    private final Binding binding;

    private MobCompatBridge(Binding binding) {
        this.binding = binding;
    }

    public static void init() {
        if (!ModList.get().isLoaded(MOD_ID)) {
            BridgeStatus.register(new BridgeStatus(
                    MOD_ID, "MCA: Mob Compatibility", BridgeStatus.State.ABSENT, "", Set.of(), ""));
            return;
        }
        String ver = ModList.get().getModContainerById(MOD_ID)
                .map(c -> c.getModInfo().getVersion().toString()).orElse("unknown");
        Binding b = Binding.probe(MagicNpcs.class.getClassLoader());
        HostPolicyHooks.setMobCompatHook(new MobCompatBridge(b));
        if (!b.operational()) {
            BridgeStatus.register(new BridgeStatus(
                    MOD_ID, "MCA: Mob Compatibility", BridgeStatus.State.UNSUPPORTED, ver, Set.of(), b.failureReason()));
            MagicNpcs.LOGGER.warn("[magicnpcs] {} {} installed but API probe failed ({}); quarantining proxy/surrender safety.",
                    MOD_ID, ver, b.failureReason());
            return;
        }
        refreshStatus(ver);
        MagicNpcs.LOGGER.info("[magicnpcs] MCA: Mob Compatibility {} safety bridge bound.", ver);
    }

    public static void refreshStatus() {
        if (!ModList.get().isLoaded(MOD_ID)) return;
        BridgeStatus existing = BridgeStatus.get(MOD_ID);
        if (existing != null && existing.isQuarantined()) return;
        String ver = ModList.get().getModContainerById(MOD_ID)
                .map(c -> c.getModInfo().getVersion().toString()).orElse("unknown");
        refreshStatus(ver);
    }

    private static void refreshStatus(String ver) {
        if (!MagicNpcsConfig.integrationMobCompatEnabled()) {
            BridgeStatus.register(new BridgeStatus(
                    MOD_ID, "MCA: Mob Compatibility", BridgeStatus.State.DISABLED, ver, Set.of(),
                    "integration.mobCompatibility is false"));
        } else {
            BridgeStatus.register(new BridgeStatus(
                    MOD_ID, "MCA: Mob Compatibility", BridgeStatus.State.ACTIVE, ver,
                    Set.of("proxy_veto", "surrender_truce", "redemption"), ""));
        }
    }

    @Override
    public boolean isQuarantined() {
        return !binding.operational();
    }

    @Override
    public boolean isProxy(Entity entity) {
        if (entity == null || !binding.operational() || !MagicNpcsConfig.integrationMobCompatEnabled()) return false;
        return invoke(binding.mhIsProxy(), entity, true);
    }

    @Override
    public boolean isSurrendered(Entity entity) {
        if (entity == null || !binding.operational() || !MagicNpcsConfig.integrationMobCompatEnabled()) return false;
        return invoke(binding.mhIsSurrendered(), entity, false);
    }

    @Override
    public boolean isCalmlySurrendered(Entity entity) {
        if (entity == null || !binding.operational() || !MagicNpcsConfig.integrationMobCompatEnabled()) return false;
        return invoke(binding.mhIsCalmlySurrendered(), entity, false);
    }

    @Override
    public boolean isRetaliating(Entity entity) {
        if (entity == null || !binding.operational() || !MagicNpcsConfig.integrationMobCompatEnabled()) return false;
        return invoke(binding.mhIsRetaliating(), entity, false);
    }

    @Override
    public boolean isRedeemedCharacter(Entity entity) {
        if (entity == null || !binding.operational() || !MagicNpcsConfig.integrationMobCompatEnabled()) return false;
        return invoke(binding.mhIsRedeemedCharacter(), entity, false);
    }

    private static boolean invoke(MethodHandle mh, Entity entity, boolean failSafe) {
        try {
            return (boolean) mh.invoke(entity);
        } catch (Throwable t) {
            return failSafe;
        }
    }
}
