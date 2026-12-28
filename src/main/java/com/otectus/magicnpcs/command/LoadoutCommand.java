package com.otectus.magicnpcs.command;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.otectus.magicnpcs.config.MagicNpcsConfig;
import com.otectus.magicnpcs.core.SpellDiagnostic;
import com.otectus.magicnpcs.core.caster.CastIntent;
import com.otectus.magicnpcs.core.caster.ManagedCasterState;
import com.otectus.magicnpcs.core.caster.RecipientPolicy;
import com.otectus.magicnpcs.core.loadout.CooldownResolver;
import com.otectus.magicnpcs.core.loadout.LoadoutCatalog;
import com.otectus.magicnpcs.core.loadout.LoadoutEntry;
import com.otectus.magicnpcs.core.loadout.LoadoutManager;
import com.otectus.magicnpcs.core.loadout.LoadoutPhase;
import com.otectus.magicnpcs.core.loadout.LoadoutProblem;
import com.otectus.magicnpcs.core.loadout.LoadoutRecord;
import com.otectus.magicnpcs.core.loadout.LoadoutResolution;
import com.otectus.magicnpcs.core.loadout.NativeAttackPolicy;
import com.otectus.magicnpcs.core.loadout.SpellcasterLoadout;
import com.otectus.magicnpcs.integration.irons.IronsBridge;
import com.otectus.magicnpcs.integration.irons.IronsSpellcasterHandler;
import com.otectus.magicnpcs.integration.irons.NpcSpellAttackGoal;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * {@code /magicnpcs loadout …} and {@code /magicnpcs validate …} — inspect the effective spellcaster
 * loadouts and every discovered loadout file.
 *
 * <p><b>Validation is the headline fix here (audit VAL-001).</b> Through 0.6.1 this command read
 * {@code LoadoutManager.snapshot()}, which contained only successfully parsed, post-override loadouts.
 * A file that failed to parse had already been logged and discarded, and a file in the wrong folder was
 * never discovered at all — so the one file most likely to be broken was the one file validation could
 * not see, and "no issues found" was reported over a rejected skeleton loadout. It now reads the whole
 * {@link LoadoutCatalog}, reports every discovered resource with its status and problems, and says
 * explicitly what it cannot know.
 *
 * <p>{@code loadout entity} also compares <em>desired</em> with <em>installed</em>: what would resolve
 * now versus what the mob's goal is actually running (audit VAL-002).
 */
public final class LoadoutCommand {

    /** Cap the per-record problem list so one bad file cannot flood a player's chat. */
    private static final int MAX_PROBLEM_ROWS = 12;
    /** Cap individual spell validation rows so large packs stay readable; grouped counts always print. */
    private static final int MAX_SPELL_ISSUE_ROWS = 20;

    private LoadoutCommand() {}

    // --- tree ----------------------------------------------------------------------------------

    /** {@code /magicnpcs loadout …} */
    public static LiteralArgumentBuilder<CommandSourceStack> loadoutNode() {
        LiteralArgumentBuilder<CommandSourceStack> node = Commands.literal("loadout")
                .requires(src -> src.hasPermission(2));
        Usage.on(node, "/magicnpcs loadout needs a subcommand:", List.of(
                new Usage.Line("/magicnpcs loadout entity <targets>",
                        "what a live mob resolved to, and what it is running"),
                new Usage.Line("/magicnpcs loadout id <entity_type>",
                        "every loadout declared for an entity type")));

        LiteralArgumentBuilder<CommandSourceStack> entity = Commands.literal("entity");
        Usage.on(entity, "/magicnpcs loadout entity needs a target selector:", List.of(
                new Usage.Line("/magicnpcs loadout entity <targets>", "one or more live mobs")));
        entity.then(Commands.argument("targets", EntityArgument.entities())
                .executes(LoadoutCommand::entity));

        LiteralArgumentBuilder<CommandSourceStack> byId = Commands.literal("id");
        Usage.on(byId, "/magicnpcs loadout id needs an entity type:", List.of(
                new Usage.Line("/magicnpcs loadout id <entity_type>", "e.g. minecraft:skeleton")));
        byId.then(Commands.argument("entity_type", ResourceLocationArgument.id())
                .suggests((ctx, b) -> SharedSuggestionProvider.suggest(
                        LoadoutManager.snapshot().keySet().stream().map(ResourceLocation::toString), b))
                .executes(LoadoutCommand::byId));

        return node.then(entity).then(byId);
    }

    /** {@code /magicnpcs validate …} */
    public static LiteralArgumentBuilder<CommandSourceStack> validateNode() {
        LiteralArgumentBuilder<CommandSourceStack> node = Commands.literal("validate")
                .requires(src -> src.hasPermission(2))
                .executes(LoadoutCommand::validateAll);

        LiteralArgumentBuilder<CommandSourceStack> resource = Commands.literal("resource");
        Usage.on(resource, "/magicnpcs validate resource needs a loadout resource id:", List.of(
                new Usage.Line("/magicnpcs validate resource <resource_id>",
                        "e.g. my_magic:skeleton — the file name without .json")));
        resource.then(Commands.argument("resource_id", ResourceLocationArgument.id())
                .suggests((ctx, b) -> SharedSuggestionProvider.suggest(
                        LoadoutManager.catalog().records().stream()
                                .map(r -> r.resourceId().toString()), b))
                .executes(LoadoutCommand::validateResource));

        LiteralArgumentBuilder<CommandSourceStack> byType = Commands.literal("id");
        Usage.on(byType, "/magicnpcs validate id needs an entity type:", List.of(
                new Usage.Line("/magicnpcs validate id <entity_type>", "e.g. minecraft:skeleton")));
        byType.then(Commands.argument("entity_type", ResourceLocationArgument.id())
                .executes(LoadoutCommand::validateType));

        return node.then(resource).then(byType);
    }

    // --- loadout entity / id ---------------------------------------------------------------------

    /** Show the resolved loadout (and per-spell skip reasons) for each targeted mob. */
    private static int entity(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        CommandSourceStack src = ctx.getSource();
        int shown = 0;
        for (Entity e : EntityArgument.getEntities(ctx, "targets")) {
            if (!(e instanceof Mob mob)) {
                continue;
            }
            shown++;
            ResourceLocation type = EntityType.getKey(mob.getType());
            // peek(), not resolve(): this command is documented as read-only, and 0.5.0's resolve()
            // wrote entity NBT and consumed the mob's RNG when a pool had more than one member (B5).
            LoadoutResolution resolution = LoadoutManager.peek(mob);
            SpellcasterLoadout rawDesired = resolution.loadout();
            SpellcasterLoadout effectiveDesired = rawDesired == null
                    ? null : com.otectus.magicnpcs.integration.irons.ResolvedPlanFactory.preview(mob).plan().loadout();
            SpellcasterLoadout desired = effectiveDesired != null ? effectiveDesired : rawDesired;
            NpcSpellAttackGoal goal = IronsSpellcasterHandler.findSpellGoal(mob);
            SpellcasterLoadout installed = goal == null ? null : goal.loadout();

            src.sendSuccess(() -> Component.literal(mob.getName().getString() + " (" + type + ")")
                    .withStyle(ChatFormatting.AQUA), false);
            describeDesiredVsInstalled(src, type, resolution, desired, installed, goal);

            SpellcasterLoadout show = installed != null ? installed : desired;
            if (show == null) {
                continue;
            }
            LivingEntity tgt = mob.getTarget();
            for (LoadoutEntry spell : show.spells()) {
                printSpellRow(src, spell, tgt, mob);
            }
        }
        if (shown == 0) {
            src.sendFailure(Component.literal("No mobs selected."));
        }
        return shown;
    }

    /**
     * Print what the mob <em>should</em> be running and what it <em>is</em> running, and say so when
     * those differ.
     *
     * <p>0.6.1 printed only the re-resolution, so after a data or context change it confidently
     * described a loadout the mob's installed goal had never seen (audit VAL-002).
     */
    private static void describeDesiredVsInstalled(CommandSourceStack src, ResourceLocation type,
                                                   LoadoutResolution resolution,
                                                   SpellcasterLoadout desired, SpellcasterLoadout installed,
                                                   NpcSpellAttackGoal goal) {
        int generation = LoadoutManager.generation();
        if (desired == null) {
            src.sendSuccess(() -> Component.literal("  Desired:   nothing — " + resolution.explain(type))
                    .withStyle(ChatFormatting.GRAY), false);
        } else {
            src.sendSuccess(() -> Component.literal("  Desired:   " + desired.source()
                            + " [" + desired.tier().label() + "]"
                            + (desired.replace() ? " [replace]" : "")
                            + "  (catalog generation " + generation + ", hash " + desired.contentHash() + ")"
                            + (resolution.pool().size() > 1
                                    ? "  — 1 of " + resolution.pool().size() + " pooled for this mob" : ""))
                    .withStyle(ChatFormatting.DARK_GRAY), false);
        }
        if (installed == null) {
            src.sendSuccess(() -> Component.literal("  Installed: no casting goal on this mob")
                    .withStyle(desired == null ? ChatFormatting.DARK_GRAY : ChatFormatting.RED), false);
        } else {
            src.sendSuccess(() -> Component.literal("  Installed: " + installed.source()
                            + "  (built for generation " + goal.builtForGeneration()
                            + ", hash " + installed.contentHash() + ")")
                    .withStyle(ChatFormatting.DARK_GRAY), false);
        }
        boolean stale = installed != null && desired != null
                && (!installed.contentHash().equals(desired.contentHash()) || goal.isStale());
        if (stale) {
            src.sendSuccess(() -> Component.literal("  Status:    STALE — this mob predates the current "
                            + "data. Run /magicnpcs reconcile " + Usage.NEAREST)
                    .withStyle(ChatFormatting.YELLOW), false);
        } else if (installed != null && desired != null) {
            src.sendSuccess(() -> Component.literal("  Status:    current").withStyle(ChatFormatting.GREEN), false);
        } else if (installed != null) {
            src.sendSuccess(() -> Component.literal("  Status:    running a loadout that no longer resolves "
                    + "— run /magicnpcs reconcile").withStyle(ChatFormatting.YELLOW), false);
        }
        ManagedCasterState state = goal == null ? null : ManagedCasterState.peek(goal.mob());
        if (state != null && state.lastResult() != null) {
            src.sendSuccess(() -> Component.literal("  Last reconcile: " + state.lastResult().describe())
                    .withStyle(ChatFormatting.DARK_GRAY), false);
        }
    }

    /** Show every loadout declared for an entity type (post-override), without live-mob context. */
    private static int byId(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack src = ctx.getSource();
        ResourceLocation type = ResourceLocationArgument.getId(ctx, "entity_type");
        List<SpellcasterLoadout> loadouts = LoadoutManager.loadoutsFor(type);
        List<LoadoutRecord> records = LoadoutManager.catalog().recordsFor(type);

        if (loadouts.isEmpty()) {
            src.sendSuccess(() -> Component.literal("No active spellcaster loadout for " + type + ".")
                    .withStyle(ChatFormatting.YELLOW), false);
            if (records.isEmpty()) {
                src.sendSuccess(() -> Component.literal("  No loadout file declares it either. Files must be at "
                                + "data/<namespace>/spellcasters/<name>.json inside a loaded datapack.")
                        .withStyle(ChatFormatting.DARK_GRAY), false);
            } else {
                // The case the reporter hit: a file exists, but it never made it into the runtime map.
                src.sendSuccess(() -> Component.literal("  " + records.size()
                                + " file(s) declare it but none is active:").withStyle(ChatFormatting.RED), false);
                records.forEach(r -> printRecord(src, r, true));
            }
            return 0;
        }
        src.sendSuccess(() -> Component.literal(type + ": " + loadouts.size() + " active loadout(s)"
                + (loadouts.size() > 1 ? " — pooled per-NPC by pool_weight unless one sets replace" : ""))
                .withStyle(ChatFormatting.AQUA), false);
        if (!MagicNpcsConfig.isLoadoutEnabledFor(type)) {
            src.sendSuccess(() -> Component.literal("  ! the [compat] toggle for namespace '"
                            + type.getNamespace() + "' is off, so these are inert. "
                            + "Set compat." + type.getNamespace() + " = true in config/magicnpcs-common.toml.")
                    .withStyle(ChatFormatting.YELLOW), false);
        }
        if (MagicNpcsConfig.isEntityTypeDisabled(type)) {
            src.sendSuccess(() -> Component.literal("  ! " + type
                            + " is listed in general.disabledEntityTypes, so these are inert.")
                    .withStyle(ChatFormatting.YELLOW), false);
        }
        for (SpellcasterLoadout loadout : loadouts) {
            src.sendSuccess(() -> Component.literal("• " + loadout.source()
                    + "  [" + loadout.tier().label() + "]"
                    + (loadout.profession() != null ? "  profession=" + loadout.profession() : "")
                    + (loadout.replace() ? "  [replace]" : "")
                    + (loadout.nativeAttack() != NativeAttackPolicy.COEXIST
                            ? "  native_attack=" + loadout.nativeAttack().jsonValue() : "")
                    + (loadout.goalPriority() != null ? "  goal_priority=" + loadout.goalPriority() : "")
                    + (loadout.casterChance() != null ? "  caster_chance=" + loadout.casterChance() : "")
                    + (loadout.globalCastCooldownTicks() != null
                            ? "  global_cast_cooldown=" + loadout.globalCastCooldownTicks() + "t" : "")
                    + "  pool_weight=" + loadout.poolWeight()).withStyle(ChatFormatting.GOLD), false);
            if (!loadout.phases().isEmpty()) {
                StringBuilder pb = new StringBuilder("  phases: ");
                for (int i = 0; i < loadout.phases().size(); i++) {
                    LoadoutPhase p = loadout.phases().get(i);
                    if (i > 0) pb.append(", ");
                    pb.append(p.id()).append("(p").append(p.priority());
                    if (p.once()) pb.append(",once");
                    if (p.hysteresis() > 0.0D) pb.append(String.format(Locale.ROOT, ",hyst=%.2f", p.hysteresis()));
                    if (p.cooldownMultiplier() != null) pb.append(",cdx=").append(p.cooldownMultiplier());
                    if (p.globalCastCooldownTicks() != null) pb.append(",gcd=").append(p.globalCastCooldownTicks()).append('t');
                    pb.append(')');
                }
                final String phaseSummary = pb.toString();
                src.sendSuccess(() -> Component.literal(phaseSummary).withStyle(ChatFormatting.DARK_AQUA), false);
            }
            for (LoadoutEntry spell : loadout.spells()) {
                printSpellRow(src, spell, null, null);
            }
        }
        // Anything declaring this type that is NOT active is exactly what a confused author needs.
        records.stream().filter(r -> r.status() != LoadoutRecord.Status.ACTIVE)
                .forEach(r -> printRecord(src, r, true));
        return loadouts.size();
    }

    // --- validate --------------------------------------------------------------------------------

    /** Report the whole catalog: counts, then every record that has something to say. */
    private static int validateAll(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack src = ctx.getSource();
        LoadoutCatalog catalog = LoadoutManager.catalog();
        LoadoutCatalog.Counts counts = catalog.counts();

        src.sendSuccess(() -> Component.literal("Magic NPCs validation (catalog generation "
                + catalog.generation() + ")").withStyle(ChatFormatting.AQUA), false);
        src.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                        "Discovered: %d  Parsed: %d  Active: %d  Shadowed: %d  Suppressed: %d  "
                                + "Rejected: %d  Skipped (mod absent): %d",
                        counts.discovered(), counts.parsed(), counts.active(), counts.shadowed(),
                        counts.suppressed(), counts.rejected(), counts.inapplicable()))
                .withStyle(counts.rejected() > 0 ? ChatFormatting.RED : ChatFormatting.WHITE), false);

        int errors = 0;
        int warnings = 0;
        for (LoadoutRecord record : catalog.records()) {
            printRecord(src, record, false);
            for (LoadoutProblem p : record.problems()) {
                if (p.severity() == LoadoutProblem.Severity.ERROR) {
                    errors++;
                } else if (p.severity() == LoadoutProblem.Severity.WARNING) {
                    warnings++;
                }
            }
        }
        // Spell-level checks need Iron's, so they are not part of the parse record.
        int[] spellIssues = validateSpells(src, catalog);
        errors += spellIssues[0];
        warnings += spellIssues[1];

        final int totalErrors = errors;
        final int totalWarnings = warnings;
        if (totalErrors == 0 && totalWarnings == 0) {
            src.sendSuccess(() -> Component.literal("Result: OK — no problems in "
                    + counts.discovered() + " discovered loadout file(s).").withStyle(ChatFormatting.GREEN), false);
        } else {
            src.sendSuccess(() -> Component.literal("Result: " + (totalErrors > 0 ? "FAILED" : "WARNINGS")
                            + " (" + totalErrors + " error(s), " + totalWarnings + " warning(s))")
                    .withStyle(totalErrors > 0 ? ChatFormatting.RED : ChatFormatting.GOLD), false);
        }
        printScopeCaveat(src);
        return totalErrors;
    }

    /**
     * State plainly what validation cannot see.
     *
     * <p>The 0.6.1 success message read "no issues found across N entity types", which a reasonable
     * person takes to mean "your pack is fine". It could not mean that: a file in the wrong folder is
     * never handed to the loader at all, and nothing about a live mob is checked here.
     */
    private static void printScopeCaveat(CommandSourceStack src) {
        src.sendSuccess(() -> Component.literal("This checks loadout FILES, not live mobs.")
                .withStyle(ChatFormatting.GRAY), false);
        src.sendSuccess(() -> Component.literal("  • A file outside data/<namespace>/spellcasters/ is never "
                        + "handed to Magic NPCs and cannot appear above at all — check the folder name "
                        + "(spellcasters, plural) and that it is directly under data/<namespace>/.")
                .withStyle(ChatFormatting.DARK_GRAY), false);
        src.sendSuccess(() -> Component.literal("  • Whether a particular mob is casting is a separate "
                        + "question: /magicnpcs why " + Usage.NEAREST)
                .withStyle(ChatFormatting.DARK_GRAY), false);
    }

    /** One focused file. */
    private static int validateResource(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack src = ctx.getSource();
        ResourceLocation id = ResourceLocationArgument.getId(ctx, "resource_id");
        LoadoutRecord record = LoadoutManager.catalog().record(id);
        if (record == null) {
            src.sendFailure(Component.literal("No loadout resource '" + id + "' was discovered. "
                    + "The id is the file path without .json, e.g. my_magic:skeleton for "
                    + "data/my_magic/spellcasters/skeleton.json."));
            return 0;
        }
        printRecord(src, record, true);
        return record.hasErrors() ? 0 : 1;
    }

    /** Every file targeting one entity type, whatever its status. */
    private static int validateType(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack src = ctx.getSource();
        ResourceLocation type = ResourceLocationArgument.getId(ctx, "entity_type");
        List<LoadoutRecord> records = LoadoutManager.catalog().recordsFor(type);
        if (records.isEmpty()) {
            src.sendSuccess(() -> Component.literal("No discovered loadout file declares " + type + ".")
                    .withStyle(ChatFormatting.YELLOW), false);
            printScopeCaveat(src);
            return 0;
        }
        src.sendSuccess(() -> Component.literal(type + ": " + records.size() + " loadout file(s)")
                .withStyle(ChatFormatting.AQUA), false);
        records.forEach(r -> printRecord(src, r, true));
        return records.size();
    }

    /**
     * Print one record's status and problems.
     *
     * @param always print even when the record is clean and active
     * @return the number of problem lines printed
     */
    private static int printRecord(CommandSourceStack src, LoadoutRecord record, boolean always) {
        boolean interesting = always || !record.problems().isEmpty()
                || record.status() == LoadoutRecord.Status.REJECTED
                || record.status() == LoadoutRecord.Status.INAPPLICABLE;
        if (!interesting) {
            return 0;
        }
        ChatFormatting colour = switch (record.status()) {
            case ACTIVE -> ChatFormatting.GREEN;
            case SHADOWED -> ChatFormatting.GRAY;
            case SUPPRESSED -> ChatFormatting.DARK_GRAY;
            case REJECTED -> ChatFormatting.RED;
            // Grey, like the other "did nothing" outcomes: an absent mod is not a failed file.
            case INAPPLICABLE -> ChatFormatting.GRAY;
        };
        String label = record.status() == LoadoutRecord.Status.INAPPLICABLE
                ? "SKIPPED (mod absent)" : record.status().toString();
        src.sendSuccess(() -> Component.literal(label + "  " + record.describeSource()
                        + (record.entityType() == null ? "" : "  → " + record.effectiveKey()))
                .withStyle(colour), false);
        int printed = 0;
        for (LoadoutProblem p : record.problems()) {
            if (printed >= MAX_PROBLEM_ROWS) {
                src.sendSuccess(() -> Component.literal("      … more problems; see latest.log")
                        .withStyle(ChatFormatting.DARK_GRAY), false);
                break;
            }
            printed++;
            src.sendSuccess(() -> Component.literal("      " + p.describe())
                    .withStyle(switch (p.severity()) {
                        case ERROR -> ChatFormatting.RED;
                        case WARNING -> ChatFormatting.YELLOW;
                        case INFO -> ChatFormatting.DARK_GRAY;
                    }), false);
        }
        return printed;
    }

    /** Iron's-side checks over the active loadouts: unknown/disabled/unsupported spells and ranges. */
    /** @return {@code {fatal, warning}} counts, so the result line tallies what was printed. */
    private static int[] validateSpells(CommandSourceStack src, LoadoutCatalog catalog) {
        int fatalIssues = 0;
        int warnIssues = 0;
        int printedIssues = 0;
        int suppressedIssues = 0;
        // Counts by provenance, plus how many entries the whitelist excludes and grouped issue buckets.
        Map<String, Integer> byProvenance = new LinkedHashMap<>();
        Map<String, Integer> issueBuckets = new LinkedHashMap<>();
        int filtered = 0;
        for (LoadoutRecord record : catalog.records()) {
            if (record.status() != LoadoutRecord.Status.ACTIVE || record.loadout() == null) {
                continue;
            }
            for (LoadoutEntry spell : record.loadout().spells()) {
                if (!LoadoutManager.liveChecks().modLoaded(spell.spell().getNamespace())) {
                    // The parser already dropped these entries; a surviving one can only come from an
                    // in-code loadout. Either way "the mod is not installed" is information, not a fault.
                    src.sendSuccess(() -> Component.literal("INFO  " + record.resourceId()
                                    + " (pack " + record.packId() + ") /spells: " + spell.spell()
                                    + " — skipped: mod not installed")
                            .withStyle(ChatFormatting.DARK_GRAY), false);
                    continue;
                }
                SpellDiagnostic d = IronsBridge.diagnose(spell.spell().toString());
                byProvenance.merge(d.provenance() == null ? "UNVERIFIED" : d.provenance(), 1, Integer::sum);
                if (d.exists() && !MagicNpcsConfig.isAllowed(d.id())) {
                    filtered++;
                }
                SpellIssue issue = spellIssue(d, spell);
                if (issue == null) {
                    continue;
                }
                issueBuckets.merge(issue.code(), 1, Integer::sum);
                if (issue.fatal()) {
                    fatalIssues++;
                } else {
                    warnIssues++;
                }
                if (printedIssues < MAX_SPELL_ISSUE_ROWS) {
                    printedIssues++;
                    final boolean fatal = issue.fatal();
                    final String message = issue.message();
                    src.sendSuccess(() -> Component.literal((fatal ? "ERROR " : "WARN  ")
                                    + record.resourceId() + " (pack " + record.packId() + ") /spells: "
                                    + spell.spell() + " — " + message)
                            .withStyle(fatal ? ChatFormatting.RED : ChatFormatting.YELLOW), false);
                } else {
                    suppressedIssues++;
                }
            }
        }
        if (suppressedIssues > 0) {
            final int hidden = suppressedIssues;
            src.sendSuccess(() -> Component.literal("… " + hidden
                            + " additional spell validation row(s) omitted; grouped summary below")
                    .withStyle(ChatFormatting.DARK_GRAY), false);
        }
        if (!issueBuckets.isEmpty()) {
            StringBuilder grouped = new StringBuilder("Spell issue summary: ");
            boolean first = true;
            for (Map.Entry<String, Integer> e : issueBuckets.entrySet()) {
                grouped.append(first ? "" : ", ").append(e.getValue()).append("× ").append(e.getKey());
                first = false;
            }
            final String groupedText = grouped.toString();
            src.sendSuccess(() -> Component.literal(groupedText).withStyle(ChatFormatting.GOLD), false);
        }
        StringBuilder summary = new StringBuilder("Spell support: ");
        if (byProvenance.isEmpty()) {
            summary.append("no spells in any active loadout");
        } else {
            boolean first = true;
            for (Map.Entry<String, Integer> e : byProvenance.entrySet()) {
                summary.append(first ? "" : ", ").append(e.getValue()).append(' ')
                        .append(e.getKey().toLowerCase(Locale.ROOT));
                first = false;
            }
        }
        final int excluded = filtered;
        summary.append("; ").append(excluded)
                .append(" excluded by spells.spellWhitelist/spellBlacklist");
        final String summaryText = summary.toString();
        src.sendSuccess(() -> Component.literal(summaryText)
                .withStyle(excluded > 0 ? ChatFormatting.YELLOW : ChatFormatting.DARK_GRAY), false);
        return new int[] {fatalIssues, warnIssues};
    }

    private record SpellIssue(String code, boolean fatal, String message) {}

    /** @return a structured validation issue for a loadout spell, or {@code null} if it looks fine. */
    private static SpellIssue spellIssue(SpellDiagnostic d, LoadoutEntry spell) {
        if (!d.exists()) {
            return new SpellIssue("UNKNOWN_SPELL", true, "unknown spell id (run /magicnpcs spells)"
                    + (d.fix() != null ? " — " + d.fix() : ""));
        }
        if (!d.enabled()) {
            return new SpellIssue("DISABLED_IN_IRONS", true, "spell is disabled in Iron's config");
        }
        if (!d.willCast()) {
            return new SpellIssue(d.unverified() ? "UNVERIFIED" : "UNSUPPORTED", true,
                    (d.unverified() ? "UNVERIFIED (" + d.provenance() + ") for mob casting: "
                            : "not castable by a mob: ")
                            + d.unsupportedReason() + (d.fix() != null ? " — " + d.fix() : ""));
        }
        if (!MagicNpcsConfig.isAllowed(d.id())) {
            return new SpellIssue("FILTERED_BY_CONFIG", false,
                    "excluded by spells.spellBlacklist or spells.spellWhitelist [FILTERED_BY_CONFIG]");
        }
        ResourceLocation canonId = ResourceLocation.tryParse(d.id());
        if (canonId == null) {
            canonId = spell.spell();
        }
        CastIntent resolvedIntent = RecipientPolicy.resolveIntent(canonId, spell.role(), spell.recipient());
        if (spell.role() == LoadoutEntry.Role.SUPPORT && resolvedIntent == null) {
            RecipientPolicy.Rule rule = RecipientPolicy.ruleFor(canonId);
            String advice;
            if (RecipientPolicy.isHazardExcluded(canonId)) {
                advice = "excluded from passive support (" + rule.note()
                        + ") — replace with a verified self/ally support spell such as "
                        + "irons_spellbooks:oakskin, evasion, heartstop, or heal [INVALID_SUPPORT_ROLE]";
            } else if (spell.recipient() != null) {
                advice = "recipient=\"" + spell.recipient().name().toLowerCase(Locale.ROOT)
                        + "\" is incompatible with its support recipient policy (" + rule.note()
                        + ") [INVALID_SUPPORT_ROLE]";
            } else {
                advice = "not a verified self/ally support spell — offensive spells cannot use role=\"support\". "
                        + "For a half-health attack phase, change to \"role\": \"attack\" with "
                        + "\"condition\": { \"self_hp_below\": 0.5 } (see docs/CASTING_AND_COMBAT.md) "
                        + "[INVALID_SUPPORT_ROLE]";
            }
            return new SpellIssue("INVALID_SUPPORT_ROLE", true, advice);
        }
        if (d.requiresTarget() && spell.role() == LoadoutEntry.Role.SUPPORT
                && resolvedIntent != CastIntent.ALLY) {
            return new SpellIssue("INVALID_SUPPORT_ROLE", true,
                    "needs a target entity and cannot self-cast under role=support — set role=\"attack\" "
                            + "(or use an ally-verified support spell) [INVALID_SUPPORT_ROLE]");
        }
        if (spell.minRange() > spell.maxRange()) {
            return new SpellIssue("BAD_RANGE", false, String.format(Locale.ROOT,
                    "min_range=%.1f is greater than max_range=%.1f — no distance can ever satisfy both, "
                            + "so this spell is never selectable",
                    spell.minRange(), spell.maxRange()));
        }
        if ((spell.castTimeTicks() != null || spell.castTimeMultiplier() != null)
                && ("INSTANT".equals(d.castType()) || "NONE".equals(d.castType()))) {
            return new SpellIssue("CAST_TIME_IGNORED", false,
                    "cast_time and cast_time_multiplier are ignored because " + spell.spell()
                            + " is " + d.castType() + " [CAST_TIME_IGNORED]");
        }
        if ("GROUND_AOE_FORWARD".equals(d.category()) && spell.maxRange() > 8.0) {
            return new SpellIssue("GROUND_AOE_RANGE", false, String.format(Locale.ROOT,
                    "forward ground-AoE with max_range=%.1f — recommend ≤5.0 "
                            + "(it lands in front of the caster, not at the target)", spell.maxRange()));
        }
        if (d.namespaceTrusted()) {
            return new SpellIssue("NAMESPACE_TRUSTED", false,
                    "namespace-trusted, not verified: CORRIDOR friendly-fire geometry and no cast-data "
                            + "guarantee; add it to a spell manifest to silence this [NAMESPACE_TRUSTED]");
        }
        return null;
    }

    // --- shared rows -----------------------------------------------------------------------------

    /** Print one spell row: the loadout fields, then its resolved Iron's diagnostic + any skip reason. */
    private static void printSpellRow(CommandSourceStack src, LoadoutEntry spell, LivingEntity target, Mob mob) {
        SpellDiagnostic d = IronsBridge.diagnose(spell.spell().toString());
        NpcSpellAttackGoal liveGoal = mob == null ? null : IronsSpellcasterHandler.findSpellGoal(mob);
        LoadoutPhase activePhase = liveGoal == null ? null : liveGoal.activePhase();
        Double phaseMult = activePhase == null ? null : activePhase.cooldownMultiplier();
        int cooldown = CooldownResolver.resolve(spell.cooldownTicks(), spell.cooldownMultiplier(),
                MagicNpcsConfig.COOLDOWN_MULTIPLIER.get(), phaseMult, d.baseCooldownTicks(),
                MagicNpcsConfig.MIN_COOLDOWN_TICKS.get());
        String head = String.format(Locale.ROOT, "  %s  lvl%d · %s%s · w%d · %s · safety %.1f%s",
                spell.spell(), spell.level(), spell.role().name().toLowerCase(Locale.ROOT),
                spell.phase() != null ? " · phase=" + spell.phase() : "",
                spell.weight(),
                describeRange(spell), spell.safetyRadius(),
                spell.requireHeldItem() ? " · needs-held-item" : "");
        // Cast-time overrides are printed only when the author set one, so a loadout on Iron's own
        // timing reads exactly as it did before 0.9.0.
        String castTime = spell.castTimeTicks() != null ? " · cast_time=" + spell.castTimeTicks() + "t" : "";
        String castTimeMult = spell.castTimeMultiplier() != null
                ? " · cast_time_multiplier=" + spell.castTimeMultiplier() + "x" : "";
        String detail = String.format(Locale.ROOT, "      %s · %s · %s (%s) · cd %dt%s%s%s%s",
                d.exists() ? d.category().toLowerCase(Locale.ROOT) : "UNKNOWN",
                d.castType().toLowerCase(Locale.ROOT), d.support().toLowerCase(Locale.ROOT),
                d.provenance() == null ? "unverified" : d.provenance().toLowerCase(Locale.ROOT),
                cooldown,
                castTime, castTimeMult,
                d.exists() && !d.enabled() ? " · DISABLED" : "",
                d.requiresTarget() ? " · needs-target" : "");
        String skip = liveSkipReason(d, spell, target, mob);

        ChatFormatting color = !d.exists() || !d.enabled() || !d.willCast()
                || (skip != null && skip.contains("[INVALID_SUPPORT_ROLE]"))
                ? ChatFormatting.RED : (skip != null ? ChatFormatting.YELLOW : ChatFormatting.GREEN);
        src.sendSuccess(() -> Component.literal(head).withStyle(color), false);
        src.sendSuccess(() -> Component.literal(detail + (skip != null ? " · skip: " + skip : ""))
                .withStyle(ChatFormatting.DARK_GRAY), false);
    }

    /** Best-effort "why wouldn't this cast right now" for a live mob (vanilla-side checks only). */
    private static String liveSkipReason(SpellDiagnostic d, LoadoutEntry spell, LivingEntity target, Mob mob) {
        if (!d.exists()) {
            return "unknown id";
        }
        if (!d.enabled()) {
            return "disabled";
        }
        if (!d.willCast()) {
            return d.unverified() ? "unverified for mob casting" : "unsupported for mobs";
        }
        if (!MagicNpcsConfig.isAllowed(d.id())) {
            return "excluded by spellWhitelist/spellBlacklist [FILTERED_BY_CONFIG]";
        }
        ResourceLocation canonId = ResourceLocation.tryParse(d.id());
        if (spell.role() == LoadoutEntry.Role.SUPPORT
                && RecipientPolicy.resolveIntent(canonId != null ? canonId : spell.spell(),
                        spell.role(), spell.recipient()) == null) {
            return "invalid support role — change to role=attack with condition.self_hp_below [INVALID_SUPPORT_ROLE]";
        }
        if (mob == null) {
            return null; // id-mode: no live context
        }
        if (d.requiresTarget() && target == null) {
            return "needs a target but the mob has none";
        }
        if (spell.role() == LoadoutEntry.Role.ATTACK && target != null) {
            double dist = Math.sqrt(mob.distanceToSqr(target));
            if (dist < spell.minRange()) {
                return String.format(Locale.ROOT, "target too close (%.1f < min %.1f)", dist, spell.minRange());
            }
            if (dist > spell.maxRange()) {
                return String.format(Locale.ROOT, "target out of range (%.1f > max %.1f)", dist, spell.maxRange());
            }
        }
        return null;
    }

    /**
     * A range window for display. SUPPORT spells are self-cast and the goal never range-checks them,
     * so the synthesized {@code 0.0} bounds printed as "range 0-0" and read like a misconfiguration.
     */
    private static String describeRange(LoadoutEntry entry) {
        if (entry.role() == LoadoutEntry.Role.SUPPORT) {
            return "self-cast";
        }
        return String.format(Locale.ROOT, "range %.0f-%.0f", entry.minRange(), entry.maxRange());
    }
}
