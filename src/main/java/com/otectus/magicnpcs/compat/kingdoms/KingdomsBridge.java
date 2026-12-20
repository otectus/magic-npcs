package com.otectus.magicnpcs.compat.kingdoms;

import com.otectus.magicnpcs.MagicNpcs;
import com.otectus.magicnpcs.compat.BridgeStatus;
import com.otectus.magicnpcs.config.MagicNpcsConfig;
import com.otectus.magicnpcs.core.assignment.HostPolicyHooks;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.fml.ModList;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Method;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Isolated P1 settlement military-site authority bridge for MCA: Kingdoms (0.6.0, modId
 * {@code mcakingdoms}) (§9 R14).
 *
 * <p>When enabled and inside a governed settlement, requires {@code canManageMilitarySites()} in
 * addition to normal MCA trust before editing an MCA guard's school or lesson. If enabled but
 * unready, temporarily refuses guard edits; if explicitly disabled in config, falls back to base
 * trust (§9 R14).
 */
public final class KingdomsBridge implements HostPolicyHooks.KingdomsHook {

    public static final String MOD_ID = "mcakingdoms";
    private static final String API_CLASS = "dev.otectus.mcakingdoms.api.authority.KingdomsAuthorityApi";
    private static final String SERVICE_CLASS = "dev.otectus.mcakingdoms.api.authority.KingdomsAuthorityService";
    private static final String VIEW_CLASS = "dev.otectus.mcakingdoms.api.authority.SettlementAuthorityView";

    public record Binding(
            boolean operational,
            String failureReason,
            MethodHandle mhFind,
            MethodHandle mhAuthorityAt,
            MethodHandle mhSettlementFound,
            MethodHandle mhCanonicalSettlementId,
            MethodHandle mhCanManageMilitarySites
    ) {
        public static Binding probe(ClassLoader loader) {
            try {
                Class<?> api = Class.forName(API_CLASS, false, loader);
                Class<?> svc = Class.forName(SERVICE_CLASS, false, loader);
                Class<?> view = Class.forName(VIEW_CLASS, false, loader);
                MethodHandles.Lookup lookup = MethodHandles.publicLookup();
                Method mFind = api.getMethod("find", MinecraftServer.class);
                Method mAt = svc.getMethod("authorityAt", ServerPlayer.class, ServerLevel.class, BlockPos.class);
                Method mFound = view.getMethod("settlementFound");
                Method mId = view.getMethod("canonicalSettlementId");
                Method mMil = view.getMethod("canManageMilitarySites");
                if (mFind.getReturnType() != Optional.class
                        || !view.isAssignableFrom(mAt.getReturnType())
                        || mFound.getReturnType() != boolean.class
                        || mId.getReturnType() != UUID.class
                        || mMil.getReturnType() != boolean.class) {
                    return new Binding(false, "unexpected signatures on KingdomsAuthorityApi",
                            null, null, null, null, null);
                }
                return new Binding(true, "",
                        lookup.unreflect(mFind), lookup.unreflect(mAt),
                        lookup.unreflect(mFound), lookup.unreflect(mId), lookup.unreflect(mMil));
            } catch (Throwable t) {
                return new Binding(false, t.getClass().getSimpleName() + ": " + t.getMessage(),
                        null, null, null, null, null);
            }
        }
    }

    private final Binding binding;

    private KingdomsBridge(Binding binding) {
        this.binding = binding;
    }

    public static void init() {
        if (!ModList.get().isLoaded(MOD_ID)) {
            BridgeStatus.register(new BridgeStatus(
                    MOD_ID, "MCA: Kingdoms", BridgeStatus.State.ABSENT, "", Set.of(), ""));
            return;
        }
        String ver = ModList.get().getModContainerById(MOD_ID)
                .map(c -> c.getModInfo().getVersion().toString()).orElse("unknown");
        Binding b = Binding.probe(MagicNpcs.class.getClassLoader());
        HostPolicyHooks.setKingdomsHook(new KingdomsBridge(b));
        if (!b.operational()) {
            BridgeStatus.register(new BridgeStatus(
                    MOD_ID, "MCA: Kingdoms", BridgeStatus.State.UNSUPPORTED, ver, Set.of(), b.failureReason()));
            MagicNpcs.LOGGER.warn("[magicnpcs] {} {} installed but API probe failed ({}); guard edits refused while enabled.",
                    MOD_ID, ver, b.failureReason());
            return;
        }
        refreshStatus(ver);
        MagicNpcs.LOGGER.info("[magicnpcs] MCA: Kingdoms {} authority bridge bound.", ver);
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
        if (!MagicNpcsConfig.integrationKingdomsEnabled()) {
            BridgeStatus.register(new BridgeStatus(
                    MOD_ID, "MCA: Kingdoms", BridgeStatus.State.DISABLED, ver, Set.of(),
                    "integration.kingdoms is false (using base MCA trust)"));
        } else {
            BridgeStatus.register(new BridgeStatus(
                    MOD_ID, "MCA: Kingdoms", BridgeStatus.State.ACTIVE, ver,
                    Set.of("settlement_military_authority"), ""));
        }
    }

    @Override
    public GuardAuthority checkGuardEditAuthority(ServerPlayer player, ServerLevel level, BlockPos pos) {
        // §9 R14: explicitly disabled falls back to base trust.
        if (!MagicNpcsConfig.integrationKingdomsEnabled()) {
            return GuardAuthority.ALLOW;
        }
        // §9 R14: enabled but unready refuses guard edits temporarily.
        if (!binding.operational() || player == null || level == null || pos == null || level.getServer() == null) {
            return new GuardAuthority(true, "message.magicnpcs.teacher.authority", null);
        }
        try {
            @SuppressWarnings("unchecked")
            Optional<Object> svcOpt = (Optional<Object>) binding.mhFind().invoke(level.getServer());
            if (svcOpt == null || svcOpt.isEmpty()) {
                return new GuardAuthority(true, "message.magicnpcs.teacher.authority", null);
            }
            Object view = binding.mhAuthorityAt().invoke(svcOpt.get(), player, level, pos);
            if (view == null) {
                return new GuardAuthority(true, "message.magicnpcs.teacher.authority", null);
            }
            boolean found = (boolean) binding.mhSettlementFound().invoke(view);
            if (!found) {
                return GuardAuthority.ALLOW; // Outside governed settlements -> base MCA trust (§9 R14).
            }
            UUID settlementId = (UUID) binding.mhCanonicalSettlementId().invoke(view);
            boolean canManage = (boolean) binding.mhCanManageMilitarySites().invoke(view);
            if (!canManage) {
                return new GuardAuthority(true, "message.magicnpcs.teacher.authority", settlementId);
            }
            return new GuardAuthority(false, null, settlementId);
        } catch (Throwable t) {
            return new GuardAuthority(true, "message.magicnpcs.teacher.authority", null);
        }
    }
}
