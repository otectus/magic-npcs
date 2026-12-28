package com.otectus.magicnpcs.integration.irons;

import com.google.gson.JsonParser;
import com.otectus.magicnpcs.MagicNpcs;
import com.otectus.magicnpcs.config.MagicNpcsConfig;
import com.otectus.magicnpcs.core.spell.SpellManifestJson;
import com.otectus.magicnpcs.core.spell.SpellManifestStore;
import com.otectus.magicnpcs.core.spell.SpellSupportResolver;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.phys.Vec3;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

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

    /** Optional directory of draft {@code *.manifest.json} files to evaluate during an unattended audit. */
    public static final String DRAFT_DIR_PROPERTY = "magicnpcs.audit.draftDir";

    /** Optional boolean: trust audited namespaces during the unattended audit so CAST mode can probe them. */
    public static final String TRUST_AUDITED_PROPERTY = "magicnpcs.audit.trustAudited";

    private SpellAuditTests() {}

    public static void run(GameTestHelper helper) {
        String rawNamespaces = System.getProperty(NAMESPACES_PROPERTY, "");
        List<String> commands = commands(rawNamespaces, System.getProperty(MODE_PROPERTY, "both"));
        if (commands.isEmpty()) {
            helper.succeed(); // the namespace was enabled without naming anything to audit
            return;
        }
        Map<ResourceLocation, SpellSupportResolver.ManifestEntry> prevManifests = SpellManifestStore.snapshot();
        List<? extends String> prevTrusted = new ArrayList<>(MagicNpcsConfig.SPELL_TRUSTED_NAMESPACES.get());
        boolean mutatedManifests = false;
        boolean mutatedTrusted = false;

        String draftDir = System.getProperty(DRAFT_DIR_PROPERTY, "").trim();
        if (!draftDir.isEmpty()) {
            Map<ResourceLocation, SpellSupportResolver.ManifestEntry> merged = new LinkedHashMap<>(prevManifests);
            Path dir = Path.of(draftDir);
            if (Files.isDirectory(dir)) {
                try (var stream = Files.list(dir)) {
                    List<Path> files = stream.filter(p -> p.getFileName().toString().endsWith(".manifest.json"))
                            .sorted().toList();
                    for (Path file : files) {
                        String stem = file.getFileName().toString().replace(".manifest.json", "")
                                .toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_.-]", "_");
                        ResourceLocation fid = ResourceLocation.fromNamespaceAndPath("audit_draft", stem);
                        var parsed = SpellManifestJson.parse(fid,
                                JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)));
                        merged.putAll(parsed.entries());
                    }
                    SpellManifestStore.replace(merged);
                    mutatedManifests = true;
                    MagicNpcs.LOGGER.info("[audit-gametest] loaded {} draft manifest row(s) from {}",
                            merged.size(), dir);
                } catch (Exception e) {
                    MagicNpcs.LOGGER.warn("[audit-gametest] failed loading draft manifests from {}: {}",
                            dir, e.toString());
                }
            }
        }
        if (Boolean.parseBoolean(System.getProperty(TRUST_AUDITED_PROPERTY, "false"))) {
            List<String> trusted = new ArrayList<>(prevTrusted);
            for (String raw : rawNamespaces.split(",")) {
                String ns = raw.trim();
                if (!ns.isEmpty() && !ns.equals("all") && !trusted.contains(ns)) {
                    trusted.add(ns);
                }
            }
            MagicNpcsConfig.SPELL_TRUSTED_NAMESPACES.set(trusted);
            MagicNpcsConfig.invalidateCaches();
            mutatedTrusted = true;
        }

        final boolean restoreManifests = mutatedManifests;
        final boolean restoreTrusted = mutatedTrusted;
        MinecraftServer server = helper.getLevel().getServer();
        server.setDifficulty(net.minecraft.world.Difficulty.NORMAL, true);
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
            boolean done = next[0] >= commands.size() && SpellAuditRun.active().isEmpty();
            if (done) {
                if (restoreManifests) {
                    SpellManifestStore.replace(prevManifests);
                }
                if (restoreTrusted) {
                    MagicNpcsConfig.SPELL_TRUSTED_NAMESPACES.set(prevTrusted);
                    MagicNpcsConfig.invalidateCaches();
                }
            }
            helper.assertTrue(done, "audit " + next[0] + "/" + commands.size() + " still running");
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
