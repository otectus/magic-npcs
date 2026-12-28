package com.otectus.magicnpcs.compat.kingdoms;

import com.otectus.magicnpcs.MagicNpcs;
import com.otectus.magicnpcs.compat.BridgeStatus;
import com.otectus.magicnpcs.config.MagicNpcsConfig;
import com.otectus.magicnpcs.core.assignment.HostPolicyHooks;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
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
    private static final String ROOT_API_CLASS = "dev.otectus.mcakingdoms.api.McaKingdomsApi";
    private static final String ROOT_SERVICE_CLASS = "dev.otectus.mcakingdoms.api.KingdomsService";
    private static final String SETTLEMENT_VIEW_CLASS = "dev.otectus.mcakingdoms.api.SettlementView";

    public record Binding(
            boolean operational,
            String failureReason,
            MethodHandle mhFind,
            MethodHandle mhAuthorityAt,
            MethodHandle mhAuthorityFor,
            MethodHandle mhSettlementFound,
            MethodHandle mhCanonicalSettlementId,
            MethodHandle mhCanManageMilitarySites,
            MethodHandle mhSettlementName,
            MethodHandle mhActingRole,
            MethodHandle mhHasLocalAuthority,
            MethodHandle mhHasRealmAuthority,
            MethodHandle mhKingdomsGet,
            MethodHandle mhGetResidence,
            MethodHandle mhGetSettlementForMcaVillage,
            MethodHandle mhSettlementViewId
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
                            null, null, null, null, null, null, null, null, null, null, null, null, null, null);
                }
                MethodHandle mhFor = optionalMethod(lookup, svc, "authorityFor", view, ServerPlayer.class, UUID.class);
                MethodHandle mhName = optionalMethod(lookup, view, "settlementName", String.class);
                MethodHandle mhRole = optionalMethod(lookup, view, "actingRole", String.class);
                MethodHandle mhLocal = optionalMethod(lookup, view, "hasLocalAuthority", boolean.class);
                MethodHandle mhRealm = optionalMethod(lookup, view, "hasRealmAuthority", boolean.class);

                MethodHandle mhKGet = null;
                MethodHandle mhRes = null;
                MethodHandle mhByVillage = null;
                MethodHandle mhViewId = null;
                try {
                    Class<?> rootApi = Class.forName(ROOT_API_CLASS, false, loader);
                    Class<?> rootSvc = Class.forName(ROOT_SERVICE_CLASS, false, loader);
                    Class<?> sView = Class.forName(SETTLEMENT_VIEW_CLASS, false, loader);
                    mhKGet = optionalMethod(lookup, rootApi, "get", rootSvc, MinecraftServer.class);
                    mhRes = optionalMethod(lookup, rootSvc, "getResidence", Optional.class, Entity.class);
                    mhByVillage = optionalMethod(lookup, rootSvc, "getSettlementForMcaVillage",
                            Optional.class, ResourceLocation.class, int.class);
                    mhViewId = optionalMethod(lookup, sView, "id", UUID.class);
                } catch (Throwable ignored) {
                    // Standalone authority jars may omit civic residence APIs; spatial fallback remains safe.
                }

                return new Binding(true, "",
                        lookup.unreflect(mFind), lookup.unreflect(mAt), mhFor,
                        lookup.unreflect(mFound), lookup.unreflect(mId), lookup.unreflect(mMil),
                        mhName, mhRole, mhLocal, mhRealm,
                        mhKGet, mhRes, mhByVillage, mhViewId);
            } catch (Throwable t) {
                return new Binding(false, t.getClass().getSimpleName() + ": " + t.getMessage(),
                        null, null, null, null, null, null, null, null, null, null, null, null, null, null);
            }
        }

        private static MethodHandle optionalMethod(MethodHandles.Lookup lookup, Class<?> cls,
                                                   String name, Class<?> expectedRet, Class<?>... params) {
            try {
                Method m = cls.getMethod(name, params);
                return expectedRet.isAssignableFrom(m.getReturnType()) ? lookup.unreflect(m) : null;
            } catch (Throwable ignored) {
                return null;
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
                    Set.of("settlement_military_authority", "mage_commissioning"), ""));
        }
    }

    @Override
    public GuardAuthority checkGuardEditAuthority(ServerPlayer player, ServerLevel level, BlockPos pos) {
        return evaluateGuardAuthority(queryAuthority(player, level, pos));
    }

    @Override
    public GuardAuthority checkGuardEditAuthority(ServerPlayer player, ServerLevel level, Mob guard) {
        return evaluateGuardAuthority(queryAuthority(player, level, guard));
    }

    private GuardAuthority evaluateGuardAuthority(SettlementAuthority auth) {
        // §9 R14: explicitly disabled falls back to base trust.
        if (!MagicNpcsConfig.integrationKingdomsEnabled()) {
            return GuardAuthority.ALLOW;
        }
        // §9 R14: enabled but unready refuses guard edits temporarily.
        if (!auth.available()) {
            return new GuardAuthority(true, "message.magicnpcs.teacher.authority", null);
        }
        if (!auth.settlementFound()) {
            return GuardAuthority.ALLOW; // Outside governed settlements -> base MCA trust (§9 R14).
        }
        if (!auth.canManageMilitarySites()) {
            return new GuardAuthority(true, "message.magicnpcs.teacher.authority", auth.settlementId());
        }
        return new GuardAuthority(false, null, auth.settlementId());
    }

    @Override
    public SettlementAuthority queryAuthority(ServerPlayer player, ServerLevel level, Mob subject) {
        if (subject == null) {
            return SettlementAuthority.UNAVAILABLE;
        }
        if (!MagicNpcsConfig.integrationKingdomsEnabled()
                || !binding.operational()
                || player == null || level == null || level.getServer() == null) {
            return SettlementAuthority.UNAVAILABLE;
        }
        UUID homeSettlementId = resolveHomeSettlementId(level, subject);
        if (homeSettlementId != null && binding.mhAuthorityFor() != null) {
            try {
                @SuppressWarnings("unchecked")
                Optional<Object> svcOpt = (Optional<Object>) binding.mhFind().invoke(level.getServer());
                if (svcOpt != null && svcOpt.isPresent()) {
                    Object view = binding.mhAuthorityFor().invoke(svcOpt.get(), player, homeSettlementId);
                    if (view != null) {
                        return toSettlementAuthority(view);
                    }
                }
            } catch (Throwable ignored) {
                // Fall back to spatial query below.
            }
        }
        return queryAuthority(player, level, subject.blockPosition());
    }

    @Override
    public SettlementAuthority queryAuthority(ServerPlayer player, ServerLevel level, BlockPos pos) {
        if (!MagicNpcsConfig.integrationKingdomsEnabled()
                || !binding.operational()
                || player == null || level == null || pos == null || level.getServer() == null) {
            return SettlementAuthority.UNAVAILABLE;
        }
        try {
            @SuppressWarnings("unchecked")
            Optional<Object> svcOpt = (Optional<Object>) binding.mhFind().invoke(level.getServer());
            if (svcOpt == null || svcOpt.isEmpty()) {
                return SettlementAuthority.UNAVAILABLE;
            }
            Object view = binding.mhAuthorityAt().invoke(svcOpt.get(), player, level, pos);
            return toSettlementAuthority(view);
        } catch (Throwable t) {
            return SettlementAuthority.UNAVAILABLE;
        }
    }

    private SettlementAuthority toSettlementAuthority(Object view) throws Throwable {
        if (view == null) {
            return SettlementAuthority.UNAVAILABLE;
        }
        boolean found = (boolean) binding.mhSettlementFound().invoke(view);
        if (!found) {
            return SettlementAuthority.NO_SETTLEMENT;
        }
        UUID settlementId = (UUID) binding.mhCanonicalSettlementId().invoke(view);
        boolean canMil = (boolean) binding.mhCanManageMilitarySites().invoke(view);
        Object rawName = binding.mhSettlementName() == null ? null : binding.mhSettlementName().invoke(view);
        String name = rawName == null ? "" : rawName.toString();
        Object rawRole = binding.mhActingRole() == null ? null : binding.mhActingRole().invoke(view);
        String role = (rawRole == null || rawRole.toString().isBlank()) ? "NONE" : rawRole.toString();
        boolean local = binding.mhHasLocalAuthority() != null && (boolean) binding.mhHasLocalAuthority().invoke(view);
        boolean realm = binding.mhHasRealmAuthority() != null && (boolean) binding.mhHasRealmAuthority().invoke(view);
        return new SettlementAuthority(true, true, settlementId, name, role, local, realm, canMil);
    }

    private UUID resolveHomeSettlementId(ServerLevel level, Mob subject) {
        if (binding.mhKingdomsGet() == null || binding.mhSettlementViewId() == null) {
            return null;
        }
        try {
            Object kSvc = binding.mhKingdomsGet().invoke(level.getServer());
            if (kSvc == null) {
                return null;
            }
            if (binding.mhGetResidence() != null) {
                Optional<?> resOpt = (Optional<?>) binding.mhGetResidence().invoke(kSvc, subject);
                if (resOpt != null && resOpt.isPresent()) {
                    UUID id = (UUID) binding.mhSettlementViewId().invoke(resOpt.get());
                    if (id != null) {
                        return id;
                    }
                }
            }
            if (binding.mhGetSettlementForMcaVillage() != null) {
                var villageOpt = HostPolicyHooks.mca().map(h -> h.homeVillageId(subject));
                if (villageOpt.isPresent() && villageOpt.get().isPresent()) {
                    int villageId = villageOpt.get().getAsInt();
                    Optional<?> setOpt = (Optional<?>) binding.mhGetSettlementForMcaVillage()
                            .invoke(kSvc, level.dimension().location(), villageId);
                    if (setOpt != null && setOpt.isPresent()) {
                        return (UUID) binding.mhSettlementViewId().invoke(setOpt.get());
                    }
                }
            }
        } catch (Throwable ignored) {
            // McaKingdomsApi not attached yet or entity has no civic record.
        }
        return null;
    }
}
