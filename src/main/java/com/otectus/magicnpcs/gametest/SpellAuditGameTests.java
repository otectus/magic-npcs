package com.otectus.magicnpcs.gametest;

import com.otectus.magicnpcs.compat.IronsCompat;
import com.otectus.magicnpcs.integration.irons.SpellAuditTests;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * The unattended form of {@code /magicnpcs audit spells}: runs the real command, through the real
 * dispatcher, for every namespace named in {@code magicnpcs.audit.namespaces}, in RESOLVE and/or CAST
 * mode, and finishes when every run has written its report.
 *
 * <p>Its own GameTest namespace ({@code magicnpcsaudit}, with its own copy of the one-block
 * {@code platform} structure, because Forge filters enabled namespaces by the template namespace) so
 * that it never runs with the ordinary suite: CAST mode really casts every spell, and a summon or an explosion in the middle of 58 other
 * tests would be noise in both. {@code -PspellAudit=<ns>[,<ns>...]} selects this namespace instead of
 * {@code magicnpcs} for the GameTest server; see {@code docs/compat/irons-addons.md} for the manifest
 * workflow it feeds ({@code tools/addon_manifest_sync.py}).
 *
 * <p>Iron's-free: everything Iron's-shaped happens in {@link SpellAuditTests}, reached only after
 * {@link IronsCompat#isLoaded()}.
 */
@GameTestHolder("magicnpcsaudit")
@PrefixGameTestTemplate(false)
public final class SpellAuditGameTests {

    private SpellAuditGameTests() {
    }

    /** Up to roughly 2.7 hours of ticks: a CAST pass over a few hundred add-on spells takes a while. */
    @GameTest(templateNamespace = "magicnpcsaudit", template = "platform", timeoutTicks = 200_000,
            required = false, batch = "spellAudit")
    public static void spellAudit(GameTestHelper helper) {
        if (!IronsCompat.isLoaded()) {
            helper.fail("the spell audit needs Iron's Spells 'n Spellbooks at runtime (-PdevRuntime)");
            return;
        }
        SpellAuditTests.run(helper);
    }
}
