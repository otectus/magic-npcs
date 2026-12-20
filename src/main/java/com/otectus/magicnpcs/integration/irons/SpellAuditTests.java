package com.otectus.magicnpcs.integration.irons;

import com.otectus.magicnpcs.MagicNpcs;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Drives {@code /magicnpcs audit spells} from a GameTest, one namespace and mode at a time.
 *
 * <p>Deliberately goes through the command dispatcher rather than calling {@link SpellAuditRun}
 * directly: the bundled spell manifests cite "RESOLVE and CAST audits", and that claim should be about
 * the command an operator can run, not about a test-only shortcut beside it.
 */
public final class SpellAuditTests {

    /** Comma-separated spell namespaces to audit, or {@code all}. Empty means "no audit requested". */
    public static final String NAMESPACES_PROPERTY = "magicnpcs.audit.namespaces";

    /** {@code resolve}, {@code cast} or {@code both} (the default). */
    public static final String MODE_PROPERTY = "magicnpcs.audit.mode";

    private SpellAuditTests() {}

    public static void run(GameTestHelper helper) {
        List<String> commands = commands(System.getProperty(NAMESPACES_PROPERTY, ""),
                System.getProperty(MODE_PROPERTY, "both"));
        if (commands.isEmpty()) {
            helper.succeed(); // the namespace was enabled without naming anything to audit
            return;
        }
        MinecraftServer server = helper.getLevel().getServer();
        CommandSourceStack source = server.createCommandSourceStack()
                .withLevel(helper.getLevel())
                .withPosition(Vec3.atBottomCenterOf(helper.absolutePos(new BlockPos(1, 2, 1))))
                .withPermission(4);
        int[] next = {0};
        helper.succeedWhen(() -> {
            if (SpellAuditRun.active().isEmpty() && next[0] < commands.size()) {
                String command = commands.get(next[0]++);
                MagicNpcs.LOGGER.info("[audit-gametest] /{}", command);
                server.getCommands().performPrefixedCommand(source, command);
            }
            helper.assertTrue(next[0] >= commands.size() && SpellAuditRun.active().isEmpty(),
                    "audit " + next[0] + "/" + commands.size() + " still running");
        });
    }

    /** The command lines for a namespace spec and mode; pure so the expansion is easy to read. */
    static List<String> commands(String namespaces, String mode) {
        String m = mode == null ? "both" : mode.trim().toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String raw : namespaces == null ? new String[0] : namespaces.split(",")) {
            String ns = raw.trim();
            if (ns.isEmpty()) {
                continue;
            }
            String filter = ns.equals("all") ? "" : " " + ns;
            if (!m.equals("cast")) {
                out.add("magicnpcs audit spells" + filter);
            }
            if (!m.equals("resolve")) {
                out.add("magicnpcs audit spells" + filter + " cast");
            }
        }
        return out;
    }
}
