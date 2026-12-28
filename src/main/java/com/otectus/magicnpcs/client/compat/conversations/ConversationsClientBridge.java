package com.otectus.magicnpcs.client.compat.conversations;

import com.otectus.magicnpcs.MagicNpcs;
import com.otectus.magicnpcs.client.tome.TomeClientHandler;
import com.otectus.magicnpcs.compat.BridgeStatus;
import com.otectus.magicnpcs.config.MagicNpcsConfig;
import com.otectus.magicnpcs.network.TeacherHintPacket;
import com.otectus.magicnpcs.network.TomeChannel;
import com.otectus.magicnpcs.network.TomeProtocol;
import com.otectus.magicnpcs.registry.MagicNpcsItems;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.InteractionHand;
import net.neoforged.fml.ModList;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Physical-client P1 cinematic dialogue hint extension for MCA: Conversations (2.1.0, modId
 * {@code mcaconversations}) (§9 R14, C02).
 *
 * <p>Strictly under {@code client/} and invoked ONLY from {@code FMLClientSetupEvent} via
 * {@code DistExecutor.unsafeRunWhenOn(Dist.CLIENT, ...)}. Registers one
 * {@code CinematicGuiExtensionSpi} exposing category {@code magicnpcs:instruction}
 * ({@code gui.magicnpcs.lessons}, order 70, hideWhenEmpty=true) and option
 * {@code magicnpcs:ask_teacher} ("What could you teach me?", order 10, teaching icon) ONLY during
 * a 1-to-1 conversation while holding the School Tome in the main hand. Clicking sends
 * {@link TeacherHintPacket} with only the villager UUID and never closes the dialogue screen.
 */
public final class ConversationsClientBridge {

    public static final String MOD_ID = "mcaconversations";
    public static final ResourceLocation EXTENSION_ID = ResourceLocation.fromNamespaceAndPath(MagicNpcs.MODID, "tome_hint");
    public static final ResourceLocation CATEGORY_ID = ResourceLocation.fromNamespaceAndPath(MagicNpcs.MODID, "instruction");
    public static final ResourceLocation OPTION_ID = ResourceLocation.fromNamespaceAndPath(MagicNpcs.MODID, "ask_teacher");
    public static final ResourceLocation TEACH_ICON = ResourceLocation.fromNamespaceAndPath(MagicNpcs.MODID, "textures/gui/tome/teach.png");

    private static final String API_CLASS = "dev.otectus.mcaconversations.api.v1.McaConversationsApi";
    private static final String REGISTRY_CLASS = "dev.otectus.mcaconversations.api.v1.spi.SocialExtensionRegistry";
    private static final String SPI_CLASS = "dev.otectus.mcaconversations.api.v1.spi.CinematicGuiExtensionSpi";
    private static final String CTX_CLASS = "dev.otectus.mcaconversations.api.v1.model.CinematicExtensionContext";
    private static final String CAT_CLASS = "dev.otectus.mcaconversations.api.v1.model.CinematicCategorySpec";
    private static final String OPT_CLASS = "dev.otectus.mcaconversations.api.v1.model.CinematicOptionSpec";

    private static final AtomicBoolean REGISTERED = new AtomicBoolean(false);
    private static volatile Binding activeBinding;
    private static volatile String detectedVersion = "";

    public record Binding(
            boolean operational,
            String failureReason,
            Class<?> spiInterface,
            MethodHandle mhExtensions,
            MethodHandle mhRegisterExtension,
            MethodHandle mhCategorySimple,
            MethodHandle mhOptionSimple,
            MethodHandle mhCtxVillagerId,
            MethodHandle mhCtxInDialogue,
            MethodHandle mhCtxInGroup,
            MethodHandle mhCtxActiveQuestionId
    ) {
        public static Binding probe(ClassLoader loader) {
            try {
                Class<?> api = Class.forName(API_CLASS, false, loader);
                Class<?> reg = Class.forName(REGISTRY_CLASS, false, loader);
                Class<?> spi = Class.forName(SPI_CLASS, false, loader);
                Class<?> ctx = Class.forName(CTX_CLASS, false, loader);
                Class<?> cat = Class.forName(CAT_CLASS, false, loader);
                Class<?> opt = Class.forName(OPT_CLASS, false, loader);
                MethodHandles.Lookup lookup = MethodHandles.publicLookup();

                Method mExt = api.getMethod("extensions");
                Method mReg = reg.getMethod("registerCinematicGuiExtension", spi);
                Method mCat = cat.getMethod("simple", ResourceLocation.class, String.class,
                        ResourceLocation.class, int.class, boolean.class);
                Method mOpt = opt.getMethod("simple", ResourceLocation.class, ResourceLocation.class,
                        Component.class, ResourceLocation.class, boolean.class, int.class);
                Method mVid = ctx.getMethod("villagerId");
                Method mDlg = ctx.getMethod("inDialogue");
                Method mGrp = ctx.getMethod("inGroupConversation");
                Method mQ = ctx.getMethod("activeQuestionId");

                if (!reg.isAssignableFrom(mExt.getReturnType())
                        || mVid.getReturnType() != UUID.class
                        || mDlg.getReturnType() != boolean.class
                        || mGrp.getReturnType() != boolean.class
                        || mQ.getReturnType() != String.class) {
                    return new Binding(false, "unexpected McaConversationsApi signatures",
                            null, null, null, null, null, null, null, null, null);
                }
                return new Binding(true, "", spi,
                        lookup.unreflect(mExt), lookup.unreflect(mReg),
                        lookup.unreflect(mCat), lookup.unreflect(mOpt),
                        lookup.unreflect(mVid), lookup.unreflect(mDlg),
                        lookup.unreflect(mGrp), lookup.unreflect(mQ));
            } catch (Throwable t) {
                return new Binding(false, t.getClass().getSimpleName() + ": " + t.getMessage(),
                        null, null, null, null, null, null, null, null, null);
            }
        }
    }

    private ConversationsClientBridge() {}

    /** Invoked on Dist.CLIENT inside FMLClientSetupEvent#enqueueWork. */
    public static void registerOnClient() {
        if (!ModList.get().isLoaded(MOD_ID)) {
            BridgeStatus.register(new BridgeStatus(
                    MOD_ID, "MCA: Conversations", BridgeStatus.State.ABSENT, "", Set.of(), ""));
            return;
        }
        if (!REGISTERED.compareAndSet(false, true)) {
            return;
        }
        String ver = ModList.get().getModContainerById(MOD_ID)
                .map(c -> c.getModInfo().getVersion().toString()).orElse("unknown");
        Binding b = Binding.probe(MagicNpcs.class.getClassLoader());
        if (!b.operational()) {
            BridgeStatus.register(new BridgeStatus(
                    MOD_ID, "MCA: Conversations", BridgeStatus.State.UNSUPPORTED, ver, Set.of(), b.failureReason()));
            MagicNpcs.LOGGER.warn("[magicnpcs] MCA: Conversations {} detected but cinematic SPI probe failed ({}); hiding option.",
                    ver, b.failureReason());
            return;
        }
        try {
            Object registry = b.mhExtensions().invoke();
            Object spiProxy = Proxy.newProxyInstance(
                    b.spiInterface().getClassLoader(),
                    new Class<?>[]{b.spiInterface()},
                    (proxy, method, args) -> handleSpiCall(b, proxy, method.getName(), args));
            b.mhRegisterExtension().invoke(registry, spiProxy);
            activeBinding = b;
            detectedVersion = ver;
            refreshStatus();
            MagicNpcs.LOGGER.info("[magicnpcs] Registered cinematic Tome hint extension with MCA: Conversations {}.", ver);
        } catch (Throwable t) {
            BridgeStatus.register(new BridgeStatus(
                    MOD_ID, "MCA: Conversations", BridgeStatus.State.ERROR, ver, Set.of(), t.toString()));
            MagicNpcs.LOGGER.warn("[magicnpcs] Failed to register MCA: Conversations extension: {}", t.toString());
        }
    }

    private static Object handleSpiCall(Binding b, Object proxy, String methodName, Object[] args) throws Throwable {
        return switch (methodName) {
            case "id" -> EXTENSION_ID;
            case "categories" -> {
                if (args != null && args.length == 1 && shouldShowInContext(b, args[0])) {
                    Object cat = b.mhCategorySimple().invoke(CATEGORY_ID, "gui.magicnpcs.lessons", TEACH_ICON, 70, true);
                    yield List.of(cat);
                }
                yield List.of();
            }
            case "options" -> {
                if (args != null && args.length == 1 && shouldShowInContext(b, args[0])) {
                    Object opt = b.mhOptionSimple().invoke(OPTION_ID, CATEGORY_ID,
                            Component.translatable("gui.magicnpcs.ask_teacher"), TEACH_ICON, true, 10);
                    yield List.of(opt);
                }
                yield List.of();
            }
            case "invokeOption" -> {
                if (args != null && args.length == 2 && OPTION_ID.equals(args[0]) && shouldShowInContext(b, args[1])) {
                    UUID villagerId = (UUID) b.mhCtxVillagerId().invoke(args[1]);
                    if (villagerId != null) {
                        TomeChannel.sendToServer(new TeacherHintPacket(villagerId));
                        yield true;
                    }
                }
                yield false;
            }
            case "headerActions", "notifications" -> List.of();
            case "invokeHeaderAction" -> false;
            case "supplementalPanelLines" -> Optional.empty();
            case "toString" -> "MagicNpcsCinematicGuiExtension";
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> args != null && args.length == 1 && proxy == args[0];
            default -> null;
        };
    }

    public static void refreshStatus() {
        Binding b = activeBinding;
        if (!REGISTERED.get() || b == null || !b.operational()) {
            return;
        }
        boolean enabled = MagicNpcsConfig.integrationConversationsEnabled();
        BridgeStatus.register(new BridgeStatus(
                MOD_ID, "MCA: Conversations",
                enabled ? BridgeStatus.State.ACTIVE : BridgeStatus.State.DISABLED,
                detectedVersion, Set.of("cinematic_ask_teacher"),
                enabled ? "" : "integration.conversations is false"));
    }

    /**
     * Show ONLY in a 1-to-1 dialogue with no conflicting active scripted question, while holding
     * the School Tome in the main hand, and with integration + server field features enabled (§9 R14).
     */
    private static boolean shouldShowInContext(Binding b, Object ctx) {
        if (ctx == null || !MagicNpcsConfig.integrationConversationsEnabled()) {
            return false;
        }
        if (TomeClientHandler.featureRevision() > 0
                && (!TomeClientHandler.hasFeature(TomeProtocol.FEAT_FIELD_ENABLED)
                || !TomeClientHandler.hasFeature(TomeProtocol.FEAT_TOME_ENABLED)
                || !TomeClientHandler.hasFeature(TomeProtocol.FEAT_CONVERSATIONS_ACTIVE))) {
            return false;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null
                || !mc.player.getItemInHand(InteractionHand.MAIN_HAND).is(MagicNpcsItems.SCHOOL_TOME.get())) {
            return false;
        }
        try {
            UUID vid = (UUID) b.mhCtxVillagerId().invoke(ctx);
            boolean inDialogue = (boolean) b.mhCtxInDialogue().invoke(ctx);
            boolean inGroup = (boolean) b.mhCtxInGroup().invoke(ctx);
            String activeQ = (String) b.mhCtxActiveQuestionId().invoke(ctx);
            return vid != null && inDialogue && !inGroup && (activeQ == null || activeQ.isBlank());
        } catch (Throwable t) {
            return false;
        }
    }
}
