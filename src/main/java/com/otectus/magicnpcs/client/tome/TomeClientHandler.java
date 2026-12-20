package com.otectus.magicnpcs.client.tome;

import com.otectus.magicnpcs.network.FeaturesPacket;
import com.otectus.magicnpcs.network.OpenTomePacket;
import com.otectus.magicnpcs.network.TomeProtocol;
import com.otectus.magicnpcs.network.TomeResultPacket;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

/**
 * Physical-client packet receiver for {@code magicnpcs:tome}. Never referenced on a dedicated
 * server except behind {@code DistExecutor.unsafeRunWhenOn(Dist.CLIENT, ...)}.
 */
public final class TomeClientHandler {

    private static volatile int featureRevision;
    private static volatile int featureBits;

    private TomeClientHandler() {}

    public static boolean hasFeature(int bit) {
        return (featureBits & bit) != 0;
    }

    public static int featureRevision() {
        return featureRevision;
    }

    public static void onFeatures(FeaturesPacket pkt) {
        featureRevision = pkt.revision();
        featureBits = pkt.featureBits();
    }

    public static void onOpenTome(OpenTomePacket pkt) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return;
        }
        if (mc.screen instanceof SchoolTomeScreen existing && existing.matchesToken(pkt.token())) {
            existing.applyOpen(pkt);
        } else {
            mc.setScreen(new SchoolTomeScreen(pkt));
        }
    }

    public static void onTomeResult(TomeResultPacket pkt) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return;
        }
        if (mc.screen instanceof SchoolTomeScreen screen) {
            if (!screen.matchesToken(pkt.token())) {
                return; // Drop late result after actor change / reopen (§13).
            }
            if (pkt.closeScreen() || pkt.code() == TomeProtocol.ResultCode.CLOSE_NOW) {
                if (pkt.messageKey() != null && !pkt.messageKey().isEmpty() && mc.player != null) {
                    mc.player.displayClientMessage(formatMessage(pkt.messageKey(), pkt.messageArgs()), true);
                }
                mc.setScreen(null);
                return;
            }
            screen.applyResult(pkt);
        }
    }

    static Component formatMessage(String key, java.util.List<String> args) {
        if (key == null || key.isEmpty()) {
            return Component.empty();
        }
        if (args == null || args.isEmpty()) {
            return Component.translatable(key);
        }
        Object[] comps = new Object[args.size()];
        for (int i = 0; i < args.size(); i++) {
            comps[i] = args.get(i);
        }
        return Component.translatable(key, comps);
    }
}
