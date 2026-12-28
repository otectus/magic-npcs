package com.otectus.magicnpcs.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.otectus.magicnpcs.core.caster.ManagedCasterState;
import com.otectus.magicnpcs.core.diag.CastTelemetry;
import com.otectus.magicnpcs.core.runtime.ServerContext;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Operator-gated bounded telemetry/trace controls: {@code /magicnpcs trace <on|off|status|recent|clear>}.
 *
 * <p>Iron's-free and zero-spam by default (tracing starts disabled). Surfaces counters, MSPT percentiles,
 * active sessions/leases, and the latest bounded trace ring entries on demand.
 */
public final class TraceCommand {
    private TraceCommand() {}

    public static LiteralArgumentBuilder<CommandSourceStack> node() {
        return Commands.literal("trace")
                .requires(src -> src.hasPermission(2))
                .executes(ctx -> status(ctx.getSource()))
                .then(Commands.literal("on").executes(ctx -> set(ctx.getSource(), true)))
                .then(Commands.literal("off").executes(ctx -> set(ctx.getSource(), false)))
                .then(Commands.literal("status").executes(ctx -> status(ctx.getSource())))
                .then(Commands.literal("recent").executes(ctx -> recent(ctx.getSource(), 12)))
                .then(Commands.literal("clear").executes(ctx -> clear(ctx.getSource())));
    }

    private static int set(CommandSourceStack src, boolean enabled) {
        CastTelemetry.setTraceEnabled(enabled);
        src.sendSuccess(() -> Component.literal("Magic NPCs casting trace "
                        + (enabled ? "ENABLED (bounded ring=" + CastTelemetry.MAX_TRACE_EVENTS + ", tick sampler="
                        + CastTelemetry.MAX_TICK_SAMPLES + ")" : "DISABLED"))
                .withStyle(enabled ? ChatFormatting.GREEN : ChatFormatting.YELLOW), false);
        return 1;
    }

    private static int clear(CommandSourceStack src) {
        CastTelemetry.clearTrace();
        src.sendSuccess(() -> Component.literal("Cleared Magic NPCs trace ring buffer and tick samples.")
                .withStyle(ChatFormatting.GRAY), false);
        return 1;
    }

    private static int status(CommandSourceStack src) {
        CastTelemetry.CounterSnapshot s = CastTelemetry.snapshot();
        ServerContext ctx = ServerContext.current();
        int leases = ctx == null ? 0 : ctx.leases().activeLeaseCount();
        int indexed = ctx == null ? 0 : ctx.indexedMobCount();
        int managed = ManagedCasterState.trackedCount();
        CastTelemetry.MsptStats mspt = CastTelemetry.msptStats();

        src.sendSuccess(() -> Component.literal("=== Magic NPCs Telemetry (trace="
                        + (CastTelemetry.isTraceEnabled() ? "ON" : "OFF") + ") ===")
                .withStyle(ChatFormatting.GOLD), false);
        src.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                        "  Casts: attempts=%d accepted=%d refused=%d completed=%d cancelled=%d pulses=%d",
                        s.attempts(), s.accepted(), s.refused(), s.completed(), s.cancelled(), s.channelPulses()))
                .withStyle(ChatFormatting.AQUA), false);
        src.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                        "  Live: sessions=%d leases=%d managedCasters=%d indexedMobs=%d reconciles=%d",
                        s.activeSessions(), leases, managed, indexed, s.reconciles()))
                .withStyle(ChatFormatting.GREEN), false);
        src.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                        "  Work: lofScans=%d (overflow=%d) supportScans=%d econSnaps=%d (dirty=%d) tickGoalScans=%d exceptions=%d backoffs=%d",
                        s.lineOfFireScans(), s.lineOfFireOverflows(), s.supportAreaScans(),
                        s.economySnapshots(), s.economyDirtyWrites(), s.livingTickGoalScans(),
                        s.spellExceptions(), s.spellBackoffs()))
                .withStyle(ChatFormatting.GRAY), false);
        if (mspt.samples() > 0) {
            src.sendSuccess(() -> Component.literal("  Tick MSPT: " + mspt.format())
                    .withStyle(ChatFormatting.YELLOW), false);
        }
        Map<String, Long> ref = CastTelemetry.refuseCountsByReason();
        if (!ref.isEmpty()) {
            src.sendSuccess(() -> Component.literal("  Refusals: " + ref)
                    .withStyle(ChatFormatting.DARK_GRAY), false);
        }
        Map<String, Long> can = CastTelemetry.cancelCountsByReason();
        if (!can.isEmpty()) {
            src.sendSuccess(() -> Component.literal("  Cancellations: " + can)
                    .withStyle(ChatFormatting.DARK_GRAY), false);
        }
        return 1;
    }

    private static int recent(CommandSourceStack src, int limit) {
        List<CastTelemetry.TraceEvent> events = CastTelemetry.recentTraces(limit);
        if (events.isEmpty()) {
            src.sendSuccess(() -> Component.literal("No trace events recorded (enable with /magicnpcs trace on).")
                    .withStyle(ChatFormatting.GRAY), false);
            return 0;
        }
        src.sendSuccess(() -> Component.literal("=== Recent Magic NPCs Trace Events (" + events.size() + ") ===")
                .withStyle(ChatFormatting.GOLD), false);
        for (CastTelemetry.TraceEvent e : events) {
            src.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                            "  t=%d [%s] %s spell=%s intent=%s cd=%d/%d(next=%d) cast=%dt wind=%dt mana=%.1f reason=%s",
                            e.gameTick(), e.stage(), e.casterType(), e.canonicalSpell(), e.roleOrIntent(),
                            e.baseCooldown(), e.effectiveCooldown(), e.nextEligibleTick(),
                            e.nativeCastTime(), e.windupTicks(), e.manaDelta(), e.reasonCode()))
                    .withStyle(ChatFormatting.WHITE), false);
        }
        return events.size();
    }
}
