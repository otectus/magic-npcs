package com.otectus.magicnpcs.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.otectus.magicnpcs.compat.IronsCompat;
import com.otectus.magicnpcs.config.MagicNpcsConfig;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;

/**
 * The single place the {@code /magicnpcs} command tree is built.
 *
 * <p>Neutral subcommands ({@code help}, {@code training}) register unconditionally so standalone
 * field-only installations have full diagnostics without Iron's Spellbooks. Iron's-dependent
 * subcommands are strictly guarded by {@link IronsCompat#isLoaded()} so no Iron's class is ever
 * classloaded when Iron's is absent.
 */
public final class MagicNpcsCommands {

    private MagicNpcsCommands() {}

    /** Build and register the whole command tree on RegisterCommandsEvent. */
    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal("magicnpcs")
                .requires(src -> src.hasPermission(0))
                .executes(HelpCommand::index);

        root.then(HelpCommand.node());
        root.then(TrainingCommand.node());
        if (IronsCompat.isLoaded()) {
            registerIronsCommands(root);
        }

        dispatcher.register(root);
    }

    /** Isolated helper so Iron's-referencing command classes are never linked when Iron's is absent. */
    private static void registerIronsCommands(LiteralArgumentBuilder<CommandSourceStack> root) {
        root.then(WhyCommand.node());
        root.then(AuditCommand.node());
        root.then(LoadoutCommand.loadoutNode());
        root.then(LoadoutCommand.validateNode());
        root.then(SpellListCommand.node());
        root.then(ConfigCommand.node());
        root.then(ReconcileCommand.node());
        boolean full = !MagicNpcsConfig.SPEC.isLoaded() || MagicNpcsConfig.SCHOOLS_COMMAND_ENABLED.get();
        root.then(full ? SchoolCommand.node() : SchoolCommand.poolOnlyNode());
    }
}
