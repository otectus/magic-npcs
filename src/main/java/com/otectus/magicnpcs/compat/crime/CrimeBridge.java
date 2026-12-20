package com.otectus.magicnpcs.compat.crime;

import com.otectus.magicnpcs.MagicNpcs;
import com.otectus.magicnpcs.compat.BridgeStatus;
import com.otectus.magicnpcs.config.MagicNpcsConfig;
import com.otectus.magicnpcs.core.assignment.HostPolicyHooks;
import net.minecraft.server.MinecraftServer;
import net.minecraftforge.fml.ModList;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Method;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Isolated P0 custody &amp; physical restraint safety bridge for MCA: Crime (1.0.1, modId
 * {@code mcacrime}) (§9 R14).
 *
 * <p>Checks {@code custody(server, uuid)} and {@code restraints(server, uuid)}
 * ({@code restrained() || tetherId().isPresent() || detentionId().isPresent()}) on the server thread
 * only. Never submits law events, forgives crimes, infers guilt from reputation, or changes restraints.
 */
public final class CrimeBridge implements HostPolicyHooks.CrimeHook {

    public static final String MOD_ID = "mcacrime";
    private static final String API_CLASS = "dev.otectus.mcacrime.api.McaCrimeApi";
    private static final String RESTRAINT_CLASS = "dev.otectus.mcacrime.api.model.RestraintView";

    public record Binding(
            boolean operational,
            String failureReason,
            MethodHandle mhCustody,
            MethodHandle mhRestraints,
            MethodHandle mhRestrained,
            MethodHandle mhTetherId,
            MethodHandle mhDetentionId
    ) {
        public static Binding probe(ClassLoader loader) {
            try {
                Class<?> api = Class.forName(API_CLASS, false, loader);
                Class<?> restraint = Class.forName(RESTRAINT_CLASS, false, loader);
                MethodHandles.Lookup lookup = MethodHandles.publicLookup();
                Method mCust = api.getMethod("custody", MinecraftServer.class, UUID.class);
                Method mRest = api.getMethod("restraints", MinecraftServer.class, UUID.class);
                Method mFlag = restraint.getMethod("restrained");
                Method mTeth = restraint.getMethod("tetherId");
                Method mDet = restraint.getMethod("detentionId");
                if (mCust.getReturnType() != Optional.class || mRest.getReturnType() != Optional.class
                        || mFlag.getReturnType() != boolean.class
                        || mTeth.getReturnType() != Optional.class || mDet.getReturnType() != Optional.class) {
                    return new Binding(false, "unexpected return types on McaCrimeApi/RestraintView",
                            null, null, null, null, null);
                }
                return new Binding(true, "",
                        lookup.unreflect(mCust), lookup.unreflect(mRest),
                        lookup.unreflect(mFlag), lookup.unreflect(mTeth), lookup.unreflect(mDet));
            } catch (Throwable t) {
                return new Binding(false, t.getClass().getSimpleName() + ": " + t.getMessage(),
                        null, null, null, null, null);
            }
        }
    }

    private final Binding binding;
    private final java.util.concurrent.atomic.AtomicBoolean runtimeErrorLogged =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    private CrimeBridge(Binding binding) {
        this.binding = binding;
    }

    public static void init() {
        if (!ModList.get().isLoaded(MOD_ID)) {
            BridgeStatus.register(new BridgeStatus(
                    MOD_ID, "MCA: Crime", BridgeStatus.State.ABSENT, "", Set.of(), ""));
            return;
        }
        String ver = ModList.get().getModContainerById(MOD_ID)
                .map(c -> c.getModInfo().getVersion().toString()).orElse("unknown");
        Binding b = Binding.probe(MagicNpcs.class.getClassLoader());
        HostPolicyHooks.setCrimeHook(new CrimeBridge(b));
        if (!b.operational()) {
            BridgeStatus.register(new BridgeStatus(
                    MOD_ID, "MCA: Crime", BridgeStatus.State.UNSUPPORTED, ver, Set.of(), b.failureReason()));
            MagicNpcs.LOGGER.warn("[magicnpcs] {} {} installed but API probe failed ({}); quarantining governed NPCs.",
                    MOD_ID, ver, b.failureReason());
            return;
        }
        refreshStatus(ver);
        MagicNpcs.LOGGER.info("[magicnpcs] MCA: Crime {} custody/restraint safety bridge bound.", ver);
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
        if (!MagicNpcsConfig.integrationCrimeEnabled()) {
            BridgeStatus.register(new BridgeStatus(
                    MOD_ID, "MCA: Crime", BridgeStatus.State.DISABLED, ver, Set.of(),
                    "integration.crime is false"));
        } else {
            BridgeStatus.register(new BridgeStatus(
                    MOD_ID, "MCA: Crime", BridgeStatus.State.ACTIVE, ver,
                    Set.of("custody_check", "restraints_check"), ""));
        }
    }

    @Override
    public boolean isQuarantined() {
        return !binding.operational();
    }

    @Override
    @SuppressWarnings("unchecked")
    public boolean isInCustodyOrRestrained(MinecraftServer server, UUID uuid) {
        if (server == null || uuid == null || !MagicNpcsConfig.integrationCrimeEnabled()) {
            return false;
        }
        if (!binding.operational()) {
            return true; // Installed but unreadable -> fail closed (§9 R14).
        }
        if (!server.isSameThread()) {
            return false; // Server-thread only contract.
        }
        try {
            Optional<?> cust = (Optional<?>) binding.mhCustody().invoke(server, uuid);
            if (cust != null && cust.isPresent()) {
                return true;
            }
            Optional<?> restOpt = (Optional<?>) binding.mhRestraints().invoke(server, uuid);
            if (restOpt != null && restOpt.isPresent()) {
                Object rv = restOpt.get();
                if ((boolean) binding.mhRestrained().invoke(rv)) {
                    return true;
                }
                Optional<?> tether = (Optional<?>) binding.mhTetherId().invoke(rv);
                if (tether != null && tether.isPresent()) {
                    return true;
                }
                Optional<?> detention = (Optional<?>) binding.mhDetentionId().invoke(rv);
                if (detention != null && detention.isPresent()) {
                    return true;
                }
            }
            return false;
        } catch (Throwable t) {
            if (runtimeErrorLogged.compareAndSet(false, true)) {
                MagicNpcs.LOGGER.warn("[magicnpcs] MCA: Crime custody check threw unexpectedly; failing closed for safety: {}",
                        t.toString());
            }
            return true;
        }
    }
}
