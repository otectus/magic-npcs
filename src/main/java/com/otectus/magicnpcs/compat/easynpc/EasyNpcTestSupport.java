package com.otectus.magicnpcs.compat.easynpc;

import de.markusbordihn.easynpc.entity.easynpc.EasyNPC;
import net.minecraft.world.entity.Mob;

import java.util.List;

/**
 * Easy NPC helpers for runtime GameTests, kept inside {@code compat.easynpc} so Easy NPC types
 * never leak into {@code integration.irons} when Easy NPC is absent (e.g. {@code irons-floor}).
 */
public final class EasyNpcTestSupport {
    private EasyNpcTestSupport() {}

    public static boolean isEasyNpc(Mob mob) {
        return mob instanceof EasyNPC<?>;
    }

    public static void executeCustomCast(Mob mob, List<String> arguments) {
        if (mob instanceof EasyNPC<?> easyNpc) {
            new EasyNpcCastAction().execute(null, easyNpc, null, arguments);
        }
    }
}
