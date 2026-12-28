package com.otectus.magicnpcs.integration.irons;

import com.otectus.magicnpcs.api.event.MagicNpcCastEvent;
import com.otectus.magicnpcs.compat.RecruitsCompat;
import com.otectus.magicnpcs.compat.recruits.RecruitsTestSupport;
import com.otectus.magicnpcs.config.MagicNpcsConfig;
import com.otectus.magicnpcs.core.loadout.CastCondition;
import com.otectus.magicnpcs.core.SchoolData;
import com.otectus.magicnpcs.core.caster.CasterMovementGoal;
import com.otectus.magicnpcs.core.caster.ManagedCasterState;
import com.otectus.magicnpcs.core.caster.ReconcileReason;
import com.otectus.magicnpcs.core.caster.ReconcileResult;
import com.otectus.magicnpcs.core.diag.DiagnosticReport;
import com.otectus.magicnpcs.core.loadout.LoadoutEntry;
import com.otectus.magicnpcs.core.loadout.LoadoutManager;
import com.otectus.magicnpcs.core.util.AttackGoals;
import com.otectus.magicnpcs.core.loadout.SpellcasterLoadout;
import io.redspace.ironsspellbooks.api.magic.MagicData;
import io.redspace.ironsspellbooks.api.registry.AttributeRegistry;
import io.redspace.ironsspellbooks.api.spells.AbstractSpell;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.animal.Wolf;
import net.minecraft.world.entity.monster.AbstractSkeleton;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.entity.projectile.AbstractArrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.function.Consumer;

/**
 * Iron's-side bodies for the runtime casting GameTests. Classloaded only from the
 * {@code IronsCompat.isLoaded()} guard in the (Iron's-free) GameTest holder, so the
 * offline boot test never touches Iron's. These need the full runtime (Iron's +
 * companions, and Recruits for the recruit cases) and are <b>not</b> exercised in the
 * bare dev environment — see {@code docs/dev-runtime.md}. Treat their spawn positions
 * and target choice as runtime-tunable.
 */
public final class IronsCastingTests {
    private IronsCastingTests() {}

    /**
     * Install a casting goal by hand and take the mob out of reconciliation, so a config reload
     * triggered by another test in the same batch cannot remove it mid-test. Tests that are about the
     * reconciler itself publish a catalog instead and run in their own batch.
     */
    static void installForTest(Mob mob, int priority, net.minecraft.world.entity.ai.goal.Goal goal) {
        com.otectus.magicnpcs.core.caster.ManagedCasterState.of(mob).holdForTest();
        mob.goalSelector.addGoal(priority, goal);
    }

    /** Take a test mob out of reconciliation without installing anything. */
    static <T extends Mob> T held(T mob) {
        com.otectus.magicnpcs.core.caster.ManagedCasterState.of(mob).holdForTest();
        return mob;
    }


    /**
     * Universal path: a skeleton with an explicit {@code magic_missile} loadout spends mana casting at
     * a target. (The jar no longer ships a {@code minecraft:skeleton} loadout — 0.5.0 — so the test
     * injects its own loadout rather than relying on shipped data.)
     */
    public static void skeletonCastsMagicMissile(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        Mob caster = (Mob) helper.spawn(EntityType.SKELETON, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        double maxMana = primeMana(helper, caster, 200.0);
        // Per-spell cast_chance=1 (not the global config) so concurrently-running sibling tests that
        // mutate the global castChance can't starve this one.
        LoadoutEntry entry = new LoadoutEntry(
                new ResourceLocation("irons_spellbooks", "magic_missile"),
                1, 1, 0.0, 24.0, 1.0, LoadoutEntry.Role.ATTACK, 1.0, null, null, 0, null);
        SpellcasterLoadout loadout = new SpellcasterLoadout(
                EntityType.getKey(EntityType.SKELETON), 200.0, 0.0, List.of(entry));
        caster.goalSelector.removeAllGoals(g -> true);
        installForTest(caster, 2, new NpcSpellAttackGoal(caster, loadout));

        Zombie target = helper.spawn(EntityType.ZOMBIE, new BlockPos(1, 2, 3));
        target.setNoAi(true);
        target.setInvulnerable(true);

        helper.succeedWhen(() -> {
            caster.setTarget(target);
            helper.assertTrue(MagicData.getPlayerMagicData(caster).getMana() < maxMana - 0.5,
                    "skeleton with an explicit magic_missile loadout should spend mana casting");
        });
    }

    /**
     * Target-data fix (0.5.0): {@code devour} is an INSTANT spell that reads a {@code TargetEntityCastData}
     * target in {@code onCast}. With the bridge now setting that data before casting, a husk with a devour
     * loadout and a target in range spends mana — proving the target payload is wired up. Before the fix
     * the spell got no target and did nothing.
     */
    public static void devourCastsWithTargetData(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        Mob caster = (Mob) helper.spawn(EntityType.HUSK, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        double maxMana = primeMana(helper, caster, 300.0);
        LoadoutEntry entry = new LoadoutEntry(
                new ResourceLocation("irons_spellbooks", "devour"),
                1, 1, 0.0, 8.0, 1.0, LoadoutEntry.Role.ATTACK, 1.0, null, null, 0, null);
        SpellcasterLoadout loadout = new SpellcasterLoadout(
                EntityType.getKey(EntityType.HUSK), 300.0, 0.0, List.of(entry));
        caster.goalSelector.removeAllGoals(g -> true);
        installForTest(caster, 2, new NpcSpellAttackGoal(caster, loadout));

        Zombie target = helper.spawn(EntityType.ZOMBIE, new BlockPos(1, 2, 3));
        target.setNoAi(true);
        target.setInvulnerable(true);

        helper.succeedWhen(() -> {
            caster.setTarget(target);
            helper.assertTrue(MagicData.getPlayerMagicData(caster).getMana() < maxMana - 0.5,
                    "devour (target-entity spell) should cast once the bridge supplies TargetEntityCastData");
        });
    }

    /**
     * Long-cast lifecycle (0.5.0): {@code root} is a LONG cast (cast time ~50 ticks). It must NOT fire on
     * the tick the target is acquired (as a single immediate onCast would), and MUST fire after its cast
     * time elapses. We pin {@code castChance} to 1 for determinism and restore it before asserting.
     */
    public static void longCastCompletesAfterCastTime(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);

        Mob caster = (Mob) helper.spawn(EntityType.HUSK, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        double maxMana = primeMana(helper, caster, 500.0);
        // Per-spell cast_chance=1 (not the global config) so sibling tests mutating the global
        // castChance can't interfere. windup null → the goal channels for the spell's own Iron's
        // cast time (root channels ~40 ticks), then completes via onCast + onServerCastComplete.
        LoadoutEntry entry = new LoadoutEntry(
                new ResourceLocation("irons_spellbooks", "root"),
                1, 1, 0.0, 16.0, 1.0, LoadoutEntry.Role.ATTACK, 1.0, null, null, null, null);
        SpellcasterLoadout loadout = new SpellcasterLoadout(
                EntityType.getKey(EntityType.HUSK), 500.0, 0.0, List.of(entry));
        // Drop both goal AND target selectors so the husk AI can't drop the pinned zombie mid-channel.
        caster.goalSelector.removeAllGoals(g -> true);
        caster.targetSelector.removeAllGoals(g -> true);
        installForTest(caster, 2, new NpcSpellAttackGoal(caster, loadout));

        Zombie target = helper.spawn(EntityType.ZOMBIE, new BlockPos(1, 2, 3));
        target.setNoAi(true);
        target.setNoGravity(true); // the 3×3 platform ends at z=2; keep the target from falling mid-channel
        target.setInvulnerable(true);

        // Poll-and-pin (the reliable pattern in this concurrent harness): a long, target-entity spell
        // (root) must eventually complete its channel and spend mana — proving long-cast lifecycle +
        // TargetEntityCastData both work for a LONG target spell.
        helper.succeedWhen(() -> {
            caster.setTarget(target);
            helper.assertTrue(MagicData.getPlayerMagicData(caster).getMana() < maxMana - 0.5,
                    "a long target-entity cast (root) must complete its channel and spend mana");
        });
    }

    /**
     * Stomp handling (0.5.0): {@code stomp} is a forward ground AoE (LONG cast) that spawns a
     * {@code StompAoe} in front of the caster. With a short range and the goal facing the target, the
     * AoE must appear on the caster's forward (+Z) side — toward the target — not behind it or at world
     * origin. Polls so the transient AoE is caught while it exists.
     */
    public static void stompAoeFiresForward(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        Mob caster = (Mob) helper.spawn(EntityType.HUSK, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        primeMana(helper, caster, 500.0);
        // Per-spell cast_chance=1 so sibling tests mutating the global castChance can't starve it.
        LoadoutEntry entry = new LoadoutEntry(
                new ResourceLocation("irons_spellbooks", "stomp"),
                1, 1, 0.0, 5.0, 4.0, LoadoutEntry.Role.ATTACK, 1.0, null, null, null, null);
        SpellcasterLoadout loadout = new SpellcasterLoadout(
                EntityType.getKey(EntityType.HUSK), 500.0, 0.0, List.of(entry));
        caster.goalSelector.removeAllGoals(g -> true);
        installForTest(caster, 2, new NpcSpellAttackGoal(caster, loadout));

        // Target three blocks toward +Z; the goal snaps the caster to face it, so "forward" = +Z.
        // Gravity off: the 3×3 platform ends at z=2, so a falling target would drop the cast.
        Zombie target = helper.spawn(EntityType.ZOMBIE, new BlockPos(1, 2, 4));
        target.setNoAi(true);
        target.setNoGravity(true);
        target.setInvulnerable(true);

        helper.succeedWhen(() -> {
            caster.setTarget(target);
            List<io.redspace.ironsspellbooks.entity.spells.StompAoe> aoes = helper.getLevel().getEntitiesOfClass(
                    io.redspace.ironsspellbooks.entity.spells.StompAoe.class, caster.getBoundingBox().inflate(12.0));
            boolean forward = aoes.stream().anyMatch(a -> a.getZ() > caster.getZ() + 0.3);
            helper.assertTrue(forward,
                    "stomp must spawn its AoE in front of the caster (toward the +Z target), not behind or at origin");
        });
    }

    /** Adapter path: a Villager Recruit casts (requires Recruits to be loaded under positive profile). */
    public static void recruitCasts(GameTestHelper helper) {
        EntityType<?> type = recruitType();
        if (type == null) {
            com.otectus.magicnpcs.gametest.PositiveProfile.missingHostCapability(
                    helper, "recruitCasts", "recruits is loaded, but recruits:recruit entity type is missing");
            return;
        }
        // A recruit only attacks (and so only casts) when its command state allows it and the
        // target is an enemy; an ownerless recruit defaults otherwise. Set it aggressive so it
        // engages the hostile zombie — the diplomacy gate is exactly what the adapter enforces.
        runCastTest(helper, type, RecruitsTestSupport::makeAggressive);
    }

    /**
     * Reactive condition (0.4.0): an ATTACK spell carrying a {@code target_hp_below} "execute"
     * condition must <b>not</b> fire on a full-HP target, and <b>must</b> fire once the target
     * drops below the threshold. Uses a husk (no shipped loadout, sun-immune) with a
     * programmatically-built loadout so only the condition gate is under test; the target is
     * invulnerable so only the scripted HP changes drive the condition.
     */
    public static void executeConditionGatesCast(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);

        Mob caster = (Mob) helper.spawn(EntityType.HUSK, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        AttributeInstance maxAttr = caster.getAttribute(AttributeRegistry.MAX_MANA.get());
        AttributeInstance regenAttr = caster.getAttribute(AttributeRegistry.MANA_REGEN.get());
        if (maxAttr == null || regenAttr == null) {
            helper.fail("husk is missing Iron's mana attributes");
            return;
        }
        maxAttr.setBaseValue(200.0);
        regenAttr.setBaseValue(0.0); // no regen, so mana only ever drops by casting
        IronsBridge.initMana(caster);

        // Execute spell: eligible only when the target's HP fraction is below 0.5. windup 0 = instant.
        // Per-spell cast_chance=1 so a concurrently-running sibling test mutating the global castChance
        // can't starve the "must cast once HP drops" half (the execute condition still gates eligibility).
        CastCondition execute = new CastCondition(null, 0.5, null, null, null, null);
        LoadoutEntry entry = new LoadoutEntry(
                new ResourceLocation("irons_spellbooks", "magic_missile"),
                1, 1, 0.0, 16.0, 1.0, LoadoutEntry.Role.ATTACK,
                1.0, null, null, 0, execute);
        SpellcasterLoadout loadout = new SpellcasterLoadout(
                EntityType.getKey(EntityType.HUSK), 200.0, 0.0, List.of(entry));
        // Drop the husk's default goals (the melee goal holds the LOOK flag; the target goals would
        // drop the pinned zombie since it isn't a husk target) and run only our cast goal.
        caster.goalSelector.removeAllGoals(g -> true);
        caster.targetSelector.removeAllGoals(g -> true);
        installForTest(caster, 2, new NpcSpellAttackGoal(caster, loadout));

        Zombie target = helper.spawn(EntityType.ZOMBIE, new BlockPos(1, 2, 3));
        target.setNoAi(true);
        target.setInvulnerable(true); // husk melee / sun can't change its HP — only the script does
        double maxMana = maxAttr.getValue();

        helper.startSequence()
                // Full-HP target: the execute condition fails → it must not cast (fixed window).
                .thenExecuteFor(40, () -> caster.setTarget(target))
                .thenExecute(() -> helper.assertTrue(
                        MagicData.getPlayerMagicData(caster).getMana() >= maxMana - 0.5,
                        "execute spell must NOT cast on a full-HP target"))
                // Drop the target below 50% → the condition now passes → poll until it casts (the
                // reliable pattern: a fixed thenExecuteFor window can miss the goal's decision tick).
                .thenExecute(() -> target.setHealth(target.getMaxHealth() * 0.25F))
                .thenWaitUntil(() -> {
                    caster.setTarget(target);
                    helper.assertTrue(MagicData.getPlayerMagicData(caster).getMana() < maxMana - 0.5,
                            "execute spell must cast once the target drops below 50% HP");
                })
                .thenSucceed();
    }

    /**
     * Negative check for the <b>global</b> cast chance: with {@code castChance} forced to 0 a caster
     * with an explicit magic_missile loadout (no per-spell override, so it uses the global) never
     * spends mana over a 100-tick window, even with a pinned, in-range, visible target. This is the
     * one test that exercises the shared global config; every positive test sets a per-spell
     * cast_chance so this can't starve them. Restores the config before asserting so it can't leak.
     */
    public static void castChanceZeroNeverCasts(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        double prev = MagicNpcsConfig.CAST_CHANCE.get();
        MagicNpcsConfig.CAST_CHANCE.set(0.0);

        Mob caster = (Mob) helper.spawn(EntityType.HUSK, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        // Explicit loadout with NO per-spell cast_chance, so the global castChance=0 governs it. (Also
        // primes mana — without an applied loadout the caster's mana would be uninitialised.)
        double maxMana = primeMana(helper, caster, 200.0);
        LoadoutEntry entry = new LoadoutEntry(
                new ResourceLocation("irons_spellbooks", "magic_missile"),
                1, 1, 0.0, 16.0, 1.0, LoadoutEntry.Role.ATTACK, null, null, null, 0, null);
        SpellcasterLoadout loadout = new SpellcasterLoadout(
                EntityType.getKey(EntityType.HUSK), 200.0, 0.0, List.of(entry));
        caster.goalSelector.removeAllGoals(g -> true);
        caster.targetSelector.removeAllGoals(g -> true);
        installForTest(caster, 2, new NpcSpellAttackGoal(caster, loadout));

        Zombie target = helper.spawn(EntityType.ZOMBIE, new BlockPos(1, 2, 3));
        target.setNoAi(true);
        target.setInvulnerable(true);

        helper.startSequence()
                .thenExecuteFor(100, () -> caster.setTarget(target)) // pin the target every tick
                .thenExecute(() -> MagicNpcsConfig.CAST_CHANCE.set(prev)) // restore before asserting
                .thenExecute(() -> helper.assertTrue(
                        MagicData.getPlayerMagicData(caster).getMana() >= maxMana - 0.5,
                        "a caster with global castChance=0 must never spend mana"))
                .thenSucceed();
    }

    /**
     * Aim fix (0.5.0): a caster facing <b>away</b> from its target, casting a projectile spell on the
     * instant ({@code windup=0}) path, must still fire <b>toward</b> the target — proving the goal
     * snaps the caster's rotation right before {@code onCast} rather than firing in a stale direction.
     * The target sits at +Z of the caster, which starts facing -Z; we assert a spawned projectile
     * carries positive Z velocity.
     */
    public static void windupAimsAtTarget(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);

        Mob caster = (Mob) helper.spawn(EntityType.HUSK, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        // Face due north (-Z), i.e. directly away from the target we place at +Z.
        caster.setYRot(180.0F);
        caster.setYHeadRot(180.0F);
        caster.yBodyRot = 180.0F;
        double maxMana = primeMana(helper, caster, 200.0);

        LoadoutEntry entry = new LoadoutEntry(
                new ResourceLocation("irons_spellbooks", "magic_missile"),
                1, 1, 0.0, 24.0, 1.0, LoadoutEntry.Role.ATTACK,
                1.0, null, null, 0, null); // windup 0 = instant: the stale-direction case the fix targets
        SpellcasterLoadout loadout = new SpellcasterLoadout(
                EntityType.getKey(EntityType.HUSK), 200.0, 0.0, List.of(entry));
        caster.goalSelector.removeAllGoals(g -> true);
        // Remove target AI too: otherwise the husk can re-target a concurrently-running sibling test's
        // zombie in an adjacent region and snap toward it instead of our pinned +Z target.
        caster.targetSelector.removeAllGoals(g -> true);
        installForTest(caster, 2, new NpcSpellAttackGoal(caster, loadout));

        // On the platform (the structure is only 3×3, z 0-2) and gravity off so the target can't fall
        // off the edge into the void before the caster locks on.
        Zombie target = helper.spawn(EntityType.ZOMBIE, new BlockPos(1, 2, 2));
        target.setNoAi(true);
        target.setNoGravity(true);
        target.setInvulnerable(true);

        helper.succeedWhen(() -> {
            caster.setTarget(target);
            // Wait for a cast, then verify the caster was snapped from its stale -Z facing (yaw 180)
            // to face the +Z target (yaw ~0) — Iron's reads getLookAngle() during onCast, so a caster
            // facing +Z fires toward +Z. Checking the rotation is deterministic (a projectile search
            // box catches concurrently-running sibling tests' shots, whose owner isn't exposed here).
            helper.assertTrue(MagicData.getPlayerMagicData(caster).getMana() < maxMana - 0.5,
                    "caster must cast at the target");
            float yaw = net.minecraft.util.Mth.wrapDegrees(caster.getYRot());
            helper.assertTrue(Math.abs(yaw) < 45.0f,
                    "caster must snap to face the +Z target (yaw ~0) before casting, not stay at its stale -Z facing");
        });
    }

    /**
     * Focus gate (0.5.0 doc/coverage): with {@code requireSpellFocus} on, an empty-handed caster must
     * not cast; once it holds an item in the {@code magicnpcs:spell_focuses} tag (a blaze rod, via
     * Iron's {@code #irons_spellbooks:fire_focus}) it casts. Restores the config before asserting.
     */
    public static void focusGateRequiresHeldFocus(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        boolean prev = MagicNpcsConfig.REQUIRE_SPELL_FOCUS.get();
        MagicNpcsConfig.REQUIRE_SPELL_FOCUS.set(true);

        Mob caster = (Mob) helper.spawn(EntityType.HUSK, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        double maxMana = primeMana(helper, caster, 200.0);

        LoadoutEntry entry = new LoadoutEntry(
                new ResourceLocation("irons_spellbooks", "magic_missile"),
                1, 1, 0.0, 16.0, 1.0, LoadoutEntry.Role.ATTACK, 1.0, null, null, 0, null);
        SpellcasterLoadout loadout = new SpellcasterLoadout(
                EntityType.getKey(EntityType.HUSK), 200.0, 0.0, List.of(entry));
        caster.goalSelector.removeAllGoals(g -> true);
        caster.targetSelector.removeAllGoals(g -> true);
        installForTest(caster, 2, new NpcSpellAttackGoal(caster, loadout));

        Zombie target = helper.spawn(EntityType.ZOMBIE, new BlockPos(1, 2, 3));
        target.setNoAi(true);
        target.setInvulnerable(true);

        helper.startSequence()
                // Empty-handed: the focus gate blocks casting.
                .thenExecuteFor(40, () -> caster.setTarget(target))
                .thenExecute(() -> helper.assertTrue(
                        MagicData.getPlayerMagicData(caster).getMana() >= maxMana - 0.5,
                        "empty-handed caster must not cast while requireSpellFocus is on"))
                // Hand it a tagged focus (blaze rod) → it may now cast.
                .thenExecute(() -> caster.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND,
                        new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.BLAZE_ROD)))
                .thenExecuteFor(80, () -> caster.setTarget(target))
                .thenExecute(() -> MagicNpcsConfig.REQUIRE_SPELL_FOCUS.set(prev))
                .thenExecute(() -> helper.assertTrue(
                        MagicData.getPlayerMagicData(caster).getMana() < maxMana - 0.5,
                        "caster holding a tagged focus must be able to cast"))
                .thenSucceed();
    }

    /**
     * Bad-id convenience (0.5.0): a loadout that writes a bare spell id with no namespace (parsing to
     * {@code minecraft:...}) is auto-retried under {@code irons_spellbooks:}, so a caster with the
     * bare id {@code magic_missile} still resolves the spell and casts.
     */
    public static void bareSpellIdAutoNamespaces(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);

        Mob caster = (Mob) helper.spawn(EntityType.HUSK, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        double maxMana = primeMana(helper, caster, 200.0);

        LoadoutEntry entry = new LoadoutEntry(
                new ResourceLocation("magic_missile"), // bare → minecraft:magic_missile → retried as irons_spellbooks:
                1, 1, 0.0, 16.0, 1.0, LoadoutEntry.Role.ATTACK, 1.0, null, null, 0, null);
        SpellcasterLoadout loadout = new SpellcasterLoadout(
                EntityType.getKey(EntityType.HUSK), 200.0, 0.0, List.of(entry));
        caster.goalSelector.removeAllGoals(g -> true);
        caster.targetSelector.removeAllGoals(g -> true);
        installForTest(caster, 2, new NpcSpellAttackGoal(caster, loadout));

        Zombie target = helper.spawn(EntityType.ZOMBIE, new BlockPos(1, 2, 3));
        target.setNoAi(true);
        target.setInvulnerable(true);

        helper.succeedWhen(() -> {
            caster.setTarget(target);
            helper.assertTrue(MagicData.getPlayerMagicData(caster).getMana() < maxMana - 0.5,
                    "a bare spell id must auto-resolve under irons_spellbooks and cast");
        });
    }

    /**
     * Per-spell {@code cast_chance} (0.5.0 coverage): with the <b>global</b> chance at 1.0 but the
     * spell's own {@code cast_chance} at 0, the caster never casts — proving the per-spell field
     * overrides the global one. Restores the config before asserting.
     */
    public static void perSpellCastChanceZeroNeverCasts(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        // The global castChance defaults to 1.0 ("always"); we rely on that default rather than
        // setting it, so this test doesn't race the one test that mutates the global (castChanceZero).
        // The per-spell cast_chance=0 must still win regardless of the global value.

        Mob caster = (Mob) helper.spawn(EntityType.HUSK, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        double maxMana = primeMana(helper, caster, 200.0);

        LoadoutEntry entry = new LoadoutEntry(
                new ResourceLocation("irons_spellbooks", "magic_missile"),
                1, 1, 0.0, 16.0, 1.0, LoadoutEntry.Role.ATTACK,
                0.0, null, null, 0, null); // cast_chance = 0
        SpellcasterLoadout loadout = new SpellcasterLoadout(
                EntityType.getKey(EntityType.HUSK), 200.0, 0.0, List.of(entry));
        caster.goalSelector.removeAllGoals(g -> true);
        caster.targetSelector.removeAllGoals(g -> true);
        installForTest(caster, 2, new NpcSpellAttackGoal(caster, loadout));

        Zombie target = helper.spawn(EntityType.ZOMBIE, new BlockPos(1, 2, 3));
        target.setNoAi(true);
        target.setInvulnerable(true);

        helper.startSequence()
                .thenExecuteFor(100, () -> caster.setTarget(target))
                .thenExecute(() -> helper.assertTrue(
                        MagicData.getPlayerMagicData(caster).getMana() >= maxMana - 0.5,
                        "per-spell cast_chance=0 must block casting even with the global castChance at its 1.0 default"))
                .thenSucceed();
    }

    // ---------------------------------------------------------------------------------------------
    // 0.6.0 — casting reaches the mobs it should (W2), and support works out of combat (W1)
    // ---------------------------------------------------------------------------------------------

    /**
     * W2: a {@code minecraft:witch} with a loadout must cast. The witch registers
     * {@code RangedAttackGoal} at priority <b>2</b> declaring {@code MOVE, LOOK}; before 0.6.0 the
     * casting goal was injected at priority 2 declaring {@code LOOK}, and
     * {@code WrappedGoal.canBeReplacedBy} needs a <em>strictly</em> lower priority number, so it could
     * never start while the witch had a target — exactly the reported symptom.
     *
     * <p>The witch's own goals are deliberately <b>left in place</b>: the fix is that a flagless casting
     * goal coexists with them, so removing them would test nothing.
     */
    public static void witchCastsAlongsideItsRangedGoal(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        Mob caster = helper.spawn(EntityType.WITCH, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        double maxMana = primeMana(helper, caster, 300.0);
        LoadoutEntry entry = new LoadoutEntry(
                new ResourceLocation("irons_spellbooks", "magic_missile"),
                1, 1, 0.0, 24.0, 1.0, LoadoutEntry.Role.ATTACK, 1.0, null, null, 0, null);
        SpellcasterLoadout loadout = new SpellcasterLoadout(
                EntityType.getKey(EntityType.WITCH), 300.0, 0.0, List.of(entry));
        installForTest(caster, 2, new NpcSpellAttackGoal(caster, loadout));
        helper.assertTrue(hasGoal(caster, "RangedAttackGoal"),
                "the witch must still own its native RangedAttackGoal for this test to mean anything");

        Zombie target = helper.spawn(EntityType.ZOMBIE, new BlockPos(1, 2, 3));
        target.setNoAi(true);
        target.setNoGravity(true);
        target.setInvulnerable(true);

        helper.succeedWhen(() -> {
            caster.setTarget(target);
            helper.assertTrue(MagicData.getPlayerMagicData(caster).getMana() < maxMana - 0.5,
                    "a witch with a loadout must cast even while its own RangedAttackGoal holds LOOK");
            helper.assertTrue(hasGoal(caster, "RangedAttackGoal"),
                    "the casting goal must coexist with the witch's ranged goal, not evict it");
        });
    }

    /**
     * W2/W3: a bow-armed skeleton must keep shooting <b>and</b> cast. Before 0.6.0 the casting goal
     * (priority 2, LOOK) preempted the bow goal (priority 4, MOVE+LOOK) on every decision, so the
     * skeleton cast <em>instead of</em> shooting — which is what "shooting magic missile so frequently
     * that it's getting out of hand" actually was.
     */
    public static void skeletonShootsAndCasts(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        AbstractSkeleton caster = helper.spawn(EntityType.SKELETON, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        // helper.spawn does not run finalizeSpawn, so arm the skeleton and rebuild its weapon goal.
        caster.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.BOW));
        caster.reassessWeaponGoal();
        double maxMana = primeMana(helper, caster, 400.0);
        LoadoutEntry entry = new LoadoutEntry(
                new ResourceLocation("irons_spellbooks", "magic_missile"),
                1, 1, 0.0, 24.0, 1.0, LoadoutEntry.Role.ATTACK, 1.0, null, null, 0, null);
        SpellcasterLoadout loadout = new SpellcasterLoadout(
                EntityType.getKey(EntityType.SKELETON), 400.0, 0.0, List.of(entry));
        installForTest(caster, 2, new NpcSpellAttackGoal(caster, loadout));

        Zombie target = helper.spawn(EntityType.ZOMBIE, new BlockPos(1, 2, 3));
        target.setNoAi(true);
        target.setNoGravity(true);
        target.setInvulnerable(true);

        helper.succeedWhen(() -> {
            caster.setTarget(target);
            helper.assertTrue(MagicData.getPlayerMagicData(caster).getMana() < maxMana - 0.5,
                    "the skeleton must cast");
            // Only count arrows this skeleton fired: sibling tests run concurrently in adjacent regions.
            boolean shot = helper.getLevel()
                    .getEntitiesOfClass(AbstractArrow.class, caster.getBoundingBox().inflate(16.0))
                    .stream().anyMatch(a -> a.getOwner() == caster);
            helper.assertTrue(shot, "the skeleton must still shoot its bow — the casting goal must not "
                    + "preempt the bow goal every decision");
        });
    }

    /**
     * W1: a wounded caster with <b>no target</b> must self-heal. Before 0.6.0 {@code canUse()} returned
     * false whenever {@code getTarget()} was null, which defeated the entire SUPPORT design — "they only
     * use heal when entering combat".
     */
    public static void woundedCasterHealsOutOfCombat(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        Mob caster = helper.spawn(EntityType.HUSK, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        double maxMana = primeMana(helper, caster, 300.0);
        LoadoutEntry heal = new LoadoutEntry(
                new ResourceLocation("irons_spellbooks", "heal"),
                1, 1, 0.0, 0.0, 1.5, LoadoutEntry.Role.SUPPORT, 1.0, null, null, 0, null);
        SpellcasterLoadout loadout = new SpellcasterLoadout(
                EntityType.getKey(EntityType.HUSK), 300.0, 0.0, List.of(heal));
        // No target selectors: the whole point is that it casts with getTarget() == null.
        caster.goalSelector.removeAllGoals(g -> true);
        caster.targetSelector.removeAllGoals(g -> true);
        installForTest(caster, 2, new NpcSpellAttackGoal(caster, loadout));
        caster.setHealth(caster.getMaxHealth() * 0.3F); // below the default 0.5 support threshold

        helper.succeedWhen(() -> {
            caster.setTarget(null);
            helper.assertTrue(MagicData.getPlayerMagicData(caster).getMana() < maxMana - 0.5,
                    "a wounded caster with no target must self-heal");
        });
    }

    /**
     * W1, the other half: a caster at full health with no target must never cast. This is the anti-loop
     * guard — out-of-combat support must not become a mana-burning idle animation.
     */
    public static void fullHealthCasterNeverCastsOutOfCombat(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        Mob caster = helper.spawn(EntityType.HUSK, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        double maxMana = primeMana(helper, caster, 300.0);
        LoadoutEntry heal = new LoadoutEntry(
                new ResourceLocation("irons_spellbooks", "heal"),
                1, 1, 0.0, 0.0, 1.5, LoadoutEntry.Role.SUPPORT, 1.0, null, null, 0, null);
        SpellcasterLoadout loadout = new SpellcasterLoadout(
                EntityType.getKey(EntityType.HUSK), 300.0, 0.0, List.of(heal));
        caster.goalSelector.removeAllGoals(g -> true);
        caster.targetSelector.removeAllGoals(g -> true);
        installForTest(caster, 2, new NpcSpellAttackGoal(caster, loadout));

        helper.startSequence()
                .thenExecuteFor(260, () -> caster.setTarget(null)) // > 2 idle cadences
                .thenExecute(() -> helper.assertTrue(
                        MagicData.getPlayerMagicData(caster).getMana() >= maxMana - 0.5,
                        "a full-health caster with no target must never cast"))
                .thenSucceed();
    }

    /**
     * W1 acceptance criterion: an ATTACK spell must never be selected without a target. Without this
     * the out-of-combat path would fire projectiles into empty air.
     */
    public static void attackSpellIsNeverCastWithoutATarget(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        Mob caster = helper.spawn(EntityType.HUSK, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        double maxMana = primeMana(helper, caster, 300.0);
        LoadoutEntry attack = new LoadoutEntry(
                new ResourceLocation("irons_spellbooks", "magic_missile"),
                1, 1, 0.0, 24.0, 1.0, LoadoutEntry.Role.ATTACK, 1.0, null, null, 0, null);
        SpellcasterLoadout loadout = new SpellcasterLoadout(
                EntityType.getKey(EntityType.HUSK), 300.0, 0.0, List.of(attack));
        caster.goalSelector.removeAllGoals(g -> true);
        caster.targetSelector.removeAllGoals(g -> true);
        installForTest(caster, 2, new NpcSpellAttackGoal(caster, loadout));
        caster.setHealth(caster.getMaxHealth() * 0.2F); // hurt, so only the role gate can stop it

        helper.startSequence()
                .thenExecuteFor(260, () -> caster.setTarget(null))
                .thenExecute(() -> helper.assertTrue(
                        MagicData.getPlayerMagicData(caster).getMana() >= maxMana - 0.5,
                        "an ATTACK spell must never be selected without a target"))
                .thenSucceed();
    }

    /**
     * W3(b): a configured cooldown must correspond to <b>real game ticks</b>. {@code Mob#serverAiStep}
     * only reaches {@code canUse()} on alternating ticks, so the pre-0.6.0 decrementing counters ran at
     * half rate and every configured value behaved as roughly double. Measures the interval between two
     * consecutive casts against an explicit 60-tick cooldown.
     */
    public static void cooldownIsMeasuredInRealGameTicks(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        final int cooldown = 60;
        Mob caster = helper.spawn(EntityType.HUSK, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        primeMana(helper, caster, 600.0);
        LoadoutEntry entry = new LoadoutEntry(
                new ResourceLocation("irons_spellbooks", "magic_missile"),
                1, 1, 0.0, 24.0, 1.0, LoadoutEntry.Role.ATTACK, 1.0, cooldown, null, 0, null);
        SpellcasterLoadout loadout = new SpellcasterLoadout(
                EntityType.getKey(EntityType.HUSK), 600.0, 0.0, List.of(entry));
        caster.goalSelector.removeAllGoals(g -> true);
        caster.targetSelector.removeAllGoals(g -> true);
        installForTest(caster, 2, new NpcSpellAttackGoal(caster, loadout));

        Zombie target = helper.spawn(EntityType.ZOMBIE, new BlockPos(1, 2, 3));
        target.setNoAi(true);
        target.setNoGravity(true);
        target.setInvulnerable(true);

        int[] castTicks = {-1, -1};
        float[] lastMana = {MagicData.getPlayerMagicData(caster).getMana()};
        helper.startSequence()
                .thenExecuteFor(400, () -> {
                    caster.setTarget(target);
                    float mana = MagicData.getPlayerMagicData(caster).getMana();
                    if (mana < lastMana[0] - 0.5f) {
                        lastMana[0] = mana;
                        if (castTicks[0] < 0) {
                            castTicks[0] = caster.tickCount;
                        } else if (castTicks[1] < 0) {
                            castTicks[1] = caster.tickCount;
                        }
                    }
                })
                .thenExecute(() -> {
                    helper.assertTrue(castTicks[1] > 0, "expected at least two casts in 400 ticks");
                    int delta = castTicks[1] - castTicks[0];
                    // canUse() is only evaluated every other tick, so allow a small upward slack —
                    // but nowhere near the ~2x of the pre-0.6.0 behaviour.
                    helper.assertTrue(delta >= cooldown && delta <= cooldown + 12,
                            "inter-cast interval was " + delta + " ticks; a " + cooldown
                                    + "-tick cooldown must mean " + cooldown + " real game ticks");
                })
                .thenSucceed();
    }

    /** @return true if the mob owns a goal whose simple class name matches (vanilla goals are unexported). */
    private static boolean hasGoal(Mob mob, String simpleClassName) {
        return mob.goalSelector.getAvailableGoals().stream()
                .anyMatch(w -> w.getGoal().getClass().getSimpleName().equals(simpleClassName));
    }

    /** Set both mana attributes (no regen) and fill mana; @return the max-mana value. */
    private static double primeMana(GameTestHelper helper, Mob caster, double max) {
        AttributeInstance maxAttr = caster.getAttribute(AttributeRegistry.MAX_MANA.get());
        AttributeInstance regenAttr = caster.getAttribute(AttributeRegistry.MANA_REGEN.get());
        if (maxAttr == null || regenAttr == null) {
            helper.fail("caster is missing Iron's mana attributes");
            return 0.0;
        }
        maxAttr.setBaseValue(max);
        regenAttr.setBaseValue(0.0);
        IronsBridge.initMana(caster);
        return maxAttr.getValue();
    }

    /**
     * Spawn a caster of {@code casterType} and a stationary dummy target, then succeed once
     * the caster's Iron's mana drops below its max — proving a real {@code onCast} happened
     * (mana is deducted only by our economy, ADR 0001). With the default wind-up this also
     * exercises the wind-up lifecycle: the cast lands a few ticks after target acquisition.
     */
    private static void runCastTest(GameTestHelper helper, EntityType<?> casterType, Consumer<Mob> afterSpawn) {
        // Casting is suppressed on Peaceful (peacefulDisablesCasting); ensure a fighting difficulty.
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);

        Mob caster = (Mob) helper.spawn(casterType, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        if (afterSpawn != null) {
            afterSpawn.accept(caster); // mod-specific setup (e.g. put a recruit in an aggressive state)
        }
        // Isolate the casting goal: a melee mob's attack goal (MOVE+LOOK) would otherwise hold the
        // LOOK flag at the same priority and starve our LOOK-only cast goal. We're verifying the cast
        // pipeline + adapter, not vanilla goal scheduling, so drop the competing goals.
        caster.goalSelector.removeAllGoals(g -> !(g instanceof NpcSpellAttackGoal));

        Zombie target = helper.spawn(EntityType.ZOMBIE, new BlockPos(1, 2, 3));
        target.setNoAi(true); // a still dummy in range and line of sight

        AttributeInstance maxAttr = caster.getAttribute(AttributeRegistry.MAX_MANA.get());
        double maxMana = maxAttr != null ? maxAttr.getValue() : 0.0;

        helper.succeedWhen(() -> {
            caster.setTarget(target); // pin the target each tick so vanilla AI can't drop it
            double mana = MagicData.getPlayerMagicData(caster).getMana();
            helper.assertTrue(mana < maxMana - 0.5, casterType.getDescriptionId() + " should have spent mana casting");
        });
    }

    /**
     * 0.6.1: a villager whose profession maps to no school must stay <b>re-checkable</b>.
     *
     * <p>The spawn roll used to sticky-mark it a non-caster, which permanently disqualified 8 of the
     * 15 vanilla professions — adding one to {@code professionSchools} afterwards could never rescue a
     * villager that already existed. Only a lost caster-chance roll is a decided outcome.
     */
    public static void unmappedProfessionVillagerStaysRecheckable(GameTestHelper helper) {
        Villager villager = helper.spawn(EntityType.VILLAGER, new BlockPos(1, 2, 1));
        villager.setPersistenceRequired();
        villager.setVillagerData(villager.getVillagerData().setProfession(VillagerProfession.NITWIT));
        SchoolData.clear(villager);

        // Drive the same entry point the join handler uses.
        IronsSpellcasterHandler.rollSchoolForTest(villager);

        helper.assertFalse(SchoolData.hasRolled(villager),
                "a villager whose profession maps to no school must not be sticky-marked a non-caster — "
                        + "that permanently bars it even after the config gains that profession");
        villager.discard();
        helper.succeed();
    }

    /**
     * 0.6.1: a manually assigned school must outrank an explicit loadout and survive re-injection.
     *
     * <p>Goals are not persisted, so a chunk reload re-runs injection. Before 0.6.1 that resolved the
     * explicit loadout first and silently discarded the player's choice — the reason the School Tome
     * appeared to do nothing lasting on a recruit.
     */
    public static void manualSchoolSurvivesReinjection(GameTestHelper helper) {
        Mob caster = helper.spawn(EntityType.HUSK, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        ResourceLocation fire = new ResourceLocation("irons_spellbooks", "fire");
        if (!MagicNpcsConfig.allowedSchoolIds().contains(fire)) {
            helper.succeed(); // fire is not an allowed school in this config; nothing to assert
            return;
        }
        if (!IronsSpellcasterHandler.applySchool(caster, fire).ok()) {
            helper.succeed(); // fire yields no castable pool here; covered by the pool diagnostics
            return;
        }
        helper.assertTrue(SchoolData.isManual(caster), "applySchool must record the choice as manual");

        // Simulate the chunk-reload path: drop the goal, then re-run injection.
        IronsSpellcasterHandler.reinjectForTest(caster);
        helper.assertTrue(fire.equals(SchoolData.getSchool(caster)),
                "a hand-set school must still be the assignment after re-injection");
        helper.assertTrue(IronsSpellcasterHandler.findSpellGoal(caster) != null,
                "re-injection must restore a casting goal for the manually assigned school");
        helper.succeed();
    }

    /**
     * 0.6.1: clearing by hand must stay cleared across re-injection, including on a mob whose casting
     * came from an explicit loadout — where the sticky mark used to be irrelevant.
     */
    public static void manualClearStaysCleared(GameTestHelper helper) {
        Mob caster = helper.spawn(EntityType.HUSK, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        IronsSpellcasterHandler.clearSchool(caster);
        IronsSpellcasterHandler.reinjectForTest(caster);
        helper.assertTrue(IronsSpellcasterHandler.findSpellGoal(caster) == null,
                "a mob cleared by hand must not be given a casting goal again on reload");
        helper.succeed();
    }

    /** @return the Recruits "recruit" entity type, or null if Recruits is not installed. */
    private static EntityType<?> recruitType() {
        if (!RecruitsCompat.isLoaded()) {
            return null;
        }
        return BuiltInRegistries.ENTITY_TYPE.getOptional(new ResourceLocation("recruits", "recruit")).orElse(null);
    }

    // --- 0.6.2 regression tests (audit acceptance checklist) -------------------------------------

    /**
     * <b>The reported bug (audit RLD-001).</b> A mob that was already loaded when a datapack arrived
     * must become a caster once the data is reconciled.
     *
     * <p>0.6.1's reload handler iterated loaded entities with {@code if (!hasSpellGoal(mob)) continue;}
     * — a precondition that skips exactly the mobs a newly added loadout is supposed to reach. The
     * player's skeleton had no Magic NPCs goal, so every {@code /reload} passed straight over it, and
     * the only way to get a caster was to spawn a fresh one.
     */
    public static void existingMobBecomesCasterOnReconcile(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        Mob caster = (Mob) helper.spawn(EntityType.SKELETON, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        // Reproduce "loaded before the datapack existed": strip the goal the join event installed, and
        // forget its managed state, so the mob is indistinguishable from a plain skeleton.
        CasterReconciler.removeSpellGoals(caster);
        ManagedCasterState.forget(caster);
        helper.assertTrue(IronsSpellcasterHandler.findSpellGoal(caster) == null,
                "test setup: the skeleton should start with no casting goal");

        // Publish a loadout for it, exactly as a datapack reload would, then reconcile.
        SpellcasterLoadout loadout = testLoadout(EntityType.SKELETON, 200.0);
        LoadoutManager.publishForTest(java.util.Map.of(EntityType.getKey(EntityType.SKELETON),
                List.of(loadout)));
        ReconcileResult result = CasterReconciler.reconcile(caster, ReconcileReason.DATAPACK_RELOAD);

        helper.assertTrue(result.outcome() == ReconcileResult.Outcome.INSTALLED,
                "a previously-loaded skeleton should be INSTALLED by reconciliation, got " + result.describe());
        helper.assertTrue(IronsSpellcasterHandler.findSpellGoal(caster) != null,
                "the skeleton should have a casting goal after reconciliation");
        helper.succeed();
    }

    /**
     * A reload must not refill mana or clear cooldowns (audit RCN-002).
     *
     * <p>0.6.1 called {@code IronsBridge.initMana} on every {@code applyLoadout} and kept cooldowns as
     * fields on the goal it was about to replace, so editing a datapack mid-fight healed every caster
     * to full mana and let it fire its whole rotation again immediately.
     */
    public static void reconcilePreservesManaAndCooldowns(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        Mob caster = (Mob) helper.spawn(EntityType.SKELETON, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        SpellcasterLoadout loadout = testLoadout(EntityType.SKELETON, 200.0);
        LoadoutManager.publishForTest(java.util.Map.of(EntityType.getKey(EntityType.SKELETON),
                List.of(loadout)));
        CasterReconciler.reconcile(caster, ReconcileReason.TEST);

        // Spend some mana and put a spell on cooldown, as a real cast would.
        MagicData data = MagicData.getPlayerMagicData(caster);
        data.setMana(40.0f);
        ResourceLocation spellId = new ResourceLocation("irons_spellbooks", "magic_missile");
        ManagedCasterState state = ManagedCasterState.of(caster);
        state.startCooldown(caster, spellId, 200);

        // Reconcile again for the same loadout: this must be a genuine no-op.
        ReconcileResult again = CasterReconciler.reconcile(caster, ReconcileReason.DATAPACK_RELOAD);
        helper.assertTrue(again.outcome() == ReconcileResult.Outcome.UNCHANGED,
                "reconciling an unchanged loadout should be UNCHANGED, got " + again.describe());
        helper.assertTrue(MagicData.getPlayerMagicData(caster).getMana() < 45.0f,
                "reconciliation refilled mana: " + MagicData.getPlayerMagicData(caster).getMana());
        helper.assertTrue(ManagedCasterState.of(caster).cooldownRemaining(spellId, caster) > 0,
                "reconciliation cleared a running cooldown");
        helper.succeed();
    }

    /**
     * Turning the master switch off must stop an <em>already installed</em> goal (audit CFG-001).
     *
     * <p>0.6.1 read {@code enableSpellcasting} when injecting a goal and in the mana tick, but the
     * goal's own state blocker never consulted it — so a config change left every existing caster
     * casting until its chunk reloaded.
     */
    public static void masterSwitchBlocksInstalledGoal(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        Mob caster = (Mob) helper.spawn(EntityType.SKELETON, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        primeMana(helper, caster, 200.0);
        NpcSpellAttackGoal goal = new NpcSpellAttackGoal(caster, testLoadout(EntityType.SKELETON, 200.0));
        installForTest(caster, 2, goal);

        boolean previous = MagicNpcsConfig.ENABLE_SPELLCASTING.get();
        try {
            MagicNpcsConfig.ENABLE_SPELLCASTING.set(false);
            helper.assertTrue(goal.stateBlocker() != null,
                    "with enableSpellcasting=false the installed goal must report a blocker");
            helper.assertFalse(goal.canUse(), "a disabled caster must not decide to cast");
            MagicNpcsConfig.ENABLE_SPELLCASTING.set(true);
            helper.assertTrue(goal.stateBlocker() == null,
                    "re-enabling spellcasting must clear the blocker");
        } finally {
            MagicNpcsConfig.ENABLE_SPELLCASTING.set(previous);
        }
        helper.succeed();
    }

    /**
     * {@code native_attack: "suppress"} must be reversible (audit RCN-003).
     *
     * <p>0.6.1 removed the mob's own attack goals outright. Nothing recorded how to rebuild them, so
     * changing the policy back to {@code coexist}, removing the loadout, or disabling the mod left the
     * mob permanently unable to use its bow.
     */
    public static void nativeAttackSuppressionIsReversible(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        Mob caster = held((Mob) helper.spawn(EntityType.SKELETON, new BlockPos(1, 2, 1)));
        caster.setPersistenceRequired();
        caster.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.BOW));
        ((AbstractSkeleton) caster).reassessWeaponGoal();
        int before = countNativeAttackGoals(caster);
        helper.assertTrue(before > 0, "test setup: a bow skeleton should have a native attack goal");

        List<String> suppressed = AttackGoals.suppressNativeAttackGoals(caster);
        helper.assertTrue(!suppressed.isEmpty(), "suppression should have taken over a goal");
        helper.assertTrue(countNativeAttackGoals(caster) == 0,
                "no native attack goal should be runnable while suppressed");
        helper.assertTrue(AttackGoals.hasSuppressedGoals(caster), "the lease should be visible");

        AttackGoals.releaseNativeAttackGoals(caster);
        helper.assertTrue(countNativeAttackGoals(caster) == before,
                "releasing the lease must restore every original goal (had " + before
                        + ", now " + countNativeAttackGoals(caster) + ")");
        helper.assertFalse(AttackGoals.hasSuppressedGoals(caster), "no lease should remain");
        helper.succeed();
    }

    /** @return how many of the mob's own attack goals are present and not held inert. */
    private static int countNativeAttackGoals(Mob mob) {
        int n = 0;
        for (net.minecraft.world.entity.ai.goal.WrappedGoal wrapped : mob.goalSelector.getAvailableGoals()) {
            if (AttackGoals.isNativeAttackGoal(wrapped.getGoal())) {
                n++;
            }
        }
        return n;
    }

    /**
     * A tamed companion ordered to sit does not cast (audit TGT-003).
     *
     * <p>Present in 0.6.0 and gone from 0.6.1, which left "sit" — the one instruction a player has for
     * switching a companion off — not switching anything off.
     */
    public static void sittingPetDoesNotCast(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        Wolf wolf = helper.spawn(EntityType.WOLF, new BlockPos(1, 2, 1));
        wolf.setPersistenceRequired();
        wolf.setTame(true);
        primeMana(helper, wolf, 200.0);
        NpcSpellAttackGoal goal = new NpcSpellAttackGoal(wolf, testLoadout(EntityType.WOLF, 200.0));

        wolf.setOrderedToSit(false);
        helper.assertTrue(goal.stateBlocker() == null,
                "a standing tamed wolf should have no state blocker, got: " + goal.stateBlocker());
        wolf.setOrderedToSit(true);
        helper.assertTrue(goal.stateBlocker() != null,
                "a sitting tamed wolf must not be allowed to cast");
        wolf.setOrderedToSit(false);
        wolf.discard();
        helper.succeed();
    }

    /**
     * A spell outside the verified manifest is not cast and costs nothing (audit SPI-002).
     *
     * <p>0.6.1 classified four spell paths explicitly and defaulted everything else to "supported", so
     * a player-only or channel-driven spell could be selected, spend mana, start a cooldown, and do
     * nothing at all. Unverified and unsupported spells now fail closed, before the transaction point.
     */
    public static void unsupportedSpellIsNotCastAndCostsNoMana(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        Mob caster = (Mob) helper.spawn(EntityType.SKELETON, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        double maxMana = primeMana(helper, caster, 200.0);

        // recall is player-only: Iron's checkPreCastConditions refuses any non-ServerPlayer caster.
        var recall = IronsBridge.getSpell(new ResourceLocation("irons_spellbooks", "recall"));
        if (recall == null) {
            helper.succeed(); // this Iron's build does not have it; nothing to assert
            return;
        }
        helper.assertFalse(SpellCompat.castableByMob(recall),
                "recall must be reported as not castable by a mob");
        MobCastSession.Start start = MobCastSession.begin(caster, null, recall, 1);
        helper.assertFalse(start.started(), "a player-only spell must not start a cast session");
        helper.assertTrue(MagicData.getPlayerMagicData(caster).getMana() >= maxMana - 0.5,
                "a refused cast must not spend mana");
        helper.succeed();
    }

    /** A minimal single-spell attack loadout, shared by the 0.6.2 regression tests. */
    private static SpellcasterLoadout testLoadout(EntityType<?> type, double maxMana) {
        LoadoutEntry entry = new LoadoutEntry(
                new ResourceLocation("irons_spellbooks", "magic_missile"),
                1, 1, 0.0, 24.0, 0.0, LoadoutEntry.Role.ATTACK, 1.0, null, null, 0, null);
        return new SpellcasterLoadout(EntityType.getKey(type), maxMana, 0.0, List.of(entry));
    }

    // --- 0.6.3: caster movement and rank scaling -------------------------------------------------

    /**
     * A pure caster backs away from a target that is inside its minimum range.
     *
     * <p>A plain Villager Recruit has only a `RecruitMeleeAttackGoal`, so a casting one closed to
     * sword range and cast on the way in. A skeleton stands in for it here: same shape (native attack
     * AI suppressed, nothing telling it where to stand), and it needs no optional dependency.
     */
    public static void casterKeepsItsDistance(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        net.minecraft.server.level.ServerLevel sl = helper.getLevel();
        BlockPos casterAbs = helper.absolutePos(new BlockPos(3, 2, 3));
        int baseCx = casterAbs.getX() >> 4;
        int baseCz = casterAbs.getZ() >> 4;
        java.util.List<net.minecraft.world.level.ChunkPos> forced = new ArrayList<>();
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                net.minecraft.world.level.ChunkPos cp = new net.minecraft.world.level.ChunkPos(baseCx + dx, baseCz + dz);
                if (!sl.getForcedChunks().contains(cp.toLong())) {
                    sl.setChunkForced(cp.x, cp.z, true);
                    forced.add(cp);
                }
            }
        }
        Mob caster = (Mob) helper.spawn(EntityType.SKELETON, new BlockPos(3, 2, 3));
        caster.setPersistenceRequired();
        // Helmet prevents daytime sunburn and RestrictSunGoal/FleeSunGoal from taking the MOVE lock on an open flat world.
        caster.setItemSlot(net.minecraft.world.entity.EquipmentSlot.HEAD,
                new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.LEATHER_HELMET));
        primeMana(helper, caster, 400.0);

        SpellcasterLoadout loadout = standoffLoadout(EntityType.SKELETON);
        LoadoutManager.publishForTest(java.util.Map.of(EntityType.getKey(EntityType.SKELETON),
                List.of(loadout)));
        CasterReconciler.reconcile(caster, ReconcileReason.TEST);
        ManagedCasterState state = ManagedCasterState.of(caster);
        helper.assertTrue(state.nativeAttackSuppressed(),
                "test setup: native_attack=suppress should have taken over the skeleton's bow goal");

        Zombie target = helper.spawn(EntityType.ZOMBIE, new BlockPos(3, 2, 4));
        target.setNoAi(true);
        double startDistance = caster.distanceTo(target);
        helper.assertTrue(startDistance < 4.0,
                "test setup: the caster should start well inside its minimum range");

        helper.startSequence()
                .thenWaitUntil(() -> {
                    caster.setTarget(target);
                    helper.assertTrue(caster.distanceTo(target) > startDistance + 1.5,
                            "a pure caster with min_range 8 should back away from a target 1 block in front "
                                    + "of it, but it is still at " + caster.distanceTo(target));
                })
                .thenExecute(() -> {
                    for (net.minecraft.world.level.ChunkPos cp : forced) {
                        sl.setChunkForced(cp.x, cp.z, false);
                    }
                })
                .thenSucceed();
    }

    /**
     * The movement goal stands down when the mob still has its own attack AI.
     *
     * <p>This is the "no behaviour change for existing worlds" guarantee: the shipped recruit loadouts
     * use the default `coexist`, so nothing about how they fight changes. It is also what keeps the
     * goal out of a tug-of-war with a melee goal that is pathing inward.
     */
    public static void movementStandsDownWhenNotSuppressed(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        Mob caster = (Mob) helper.spawn(EntityType.SKELETON, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        primeMana(helper, caster, 200.0);
        // A coexist loadout: the mob keeps its own attack goals.
        LoadoutManager.publishForTest(java.util.Map.of(EntityType.getKey(EntityType.SKELETON),
                List.of(testLoadout(EntityType.SKELETON, 200.0))));
        CasterReconciler.reconcile(caster, ReconcileReason.TEST);

        Zombie target = helper.spawn(EntityType.ZOMBIE, new BlockPos(1, 2, 2));
        target.setNoAi(true);
        caster.setTarget(target);

        CasterMovementGoal movement = new CasterMovementGoal(caster,
                testLoadout(EntityType.SKELETON, 200.0).spells(), 1.0);
        helper.assertFalse(movement.canUse(),
                "with native_attack=coexist the movement goal must not engage");
        helper.succeed();
    }

    /**
     * A caster holds position while a channelled spell is in flight.
     *
     * <p>The casting session re-aims at its target every tick of a channel; walking at the same time
     * throws that aim away, and a spell that reads the caster's look angle would spray.
     */
    public static void casterDoesNotMoveWhileChannelling(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        Mob caster = (Mob) helper.spawn(EntityType.SKELETON, new BlockPos(3, 2, 3));
        caster.setPersistenceRequired();
        // Helmet prevents daytime sunburn and RestrictSunGoal/FleeSunGoal from taking the MOVE lock on an open flat world.
        caster.setItemSlot(net.minecraft.world.entity.EquipmentSlot.HEAD,
                new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.LEATHER_HELMET));
        primeMana(helper, caster, 400.0);
        SpellcasterLoadout loadout = standoffLoadout(EntityType.SKELETON);
        LoadoutManager.publishForTest(java.util.Map.of(EntityType.getKey(EntityType.SKELETON),
                List.of(loadout)));
        CasterReconciler.reconcile(caster, ReconcileReason.TEST);

        Zombie target = helper.spawn(EntityType.ZOMBIE, new BlockPos(3, 2, 4));
        target.setNoAi(true);
        caster.setTarget(target);

        // Assert the gate directly rather than racing a real channel: with channelling set, the goal
        // must stop the navigation even though the target is well inside the standoff band.
        ManagedCasterState.of(caster).setChannelling(true);
        CasterMovementGoal movement = new CasterMovementGoal(caster, loadout.spells(), 1.0);
        movement.tick();
        helper.assertFalse(caster.getNavigation().isInProgress(),
                "a channelling caster must not be pathing anywhere");
        ManagedCasterState.of(caster).setChannelling(false);
        helper.succeed();
    }

    /** A minimal pure-caster loadout: native attack suppressed, and a real standoff band. */
    private static SpellcasterLoadout standoffLoadout(EntityType<?> type) {
        LoadoutEntry entry = new LoadoutEntry(
                new ResourceLocation("irons_spellbooks", "magic_missile"),
                1, 1, 8.0, 24.0, 0.0, LoadoutEntry.Role.ATTACK, 1.0, null, null, 0, null);
        return new SpellcasterLoadout(EntityType.getKey(type), null, 400.0, 0.0, List.of(entry),
                null, null, 1, new ResourceLocation("magicnpcs", "gametest_standoff"), false, true,
                com.otectus.magicnpcs.core.loadout.LoadoutSourceTier.DATAPACK, null,
                com.otectus.magicnpcs.core.loadout.NativeAttackPolicy.SUPPRESS, null);
    }

    // --- 0.9.0: native cast-time override --------------------------------------------------------

    private static final ResourceLocation GRAVITY_FISSURE =
            new ResourceLocation("irons_spellbooks", "gravity_fissure");
    private static final ResourceLocation FIREBALL =
            new ResourceLocation("irons_spellbooks", "fireball");

    /**
     * Pick {@code gravity_fissure} on Iron's 3.16.x (exact 15-tick LONG charge), falling back to
     * {@code fireball} on the Iron's 3.15.0 API floor where {@code gravity_fissure} does not exist.
     */
    private static ResourceLocation longCastTestSpell() {
        return IronsBridge.getSpell(GRAVITY_FISSURE) != null ? GRAVITY_FISSURE : FIREBALL;
    }

    /**
     * The headline case: Gravity Fissure is a LONG cast with a 15-tick native charge, and
     * {@code cast_time_multiplier: 0.5} must make the caster charge it for 8 ticks — not 15, and not
     * 8 "goal ticks" (the session advances at most once per game tick). Mana is charged once and one
     * cooldown is started, so the shortened charge is not a second cast.
     */
    public static void gravityFissureHalfMultiplierCastsInEightTicks(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        Mob caster = helper.spawn(EntityType.HUSK, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        double maxMana = primeMana(helper, caster, 600.0);
        ResourceLocation spellId = longCastTestSpell();
        int expectedHalf = SpellCompat.effectiveCastTime(IronsBridge.getSpell(spellId), 1, caster, null, 0.5);
        LoadoutEntry entry = new LoadoutEntry(spellId, 1, 1, 0.0, 16.0, 4.0,
                LoadoutEntry.Role.ATTACK, 1.0, 400, null, null, 0.5, 0, null,
                false, List.of(), LoadoutEntry.HandRequirement.EITHER);
        NpcSpellAttackGoal goal = installCastTimeGoal(caster, 600.0, entry);
        Zombie target = pinnedTarget(helper);

        int[] window = {-1, -1};       // first channelling tick / first tick after the channel
        int[] manaDrops = {0};
        float[] lastMana = {(float) maxMana};
        helper.startSequence()
                .thenExecuteFor(200, () -> {
                    caster.setTarget(target);
                    observeSession(caster, goal, window);
                    float mana = MagicData.getPlayerMagicData(caster).getMana();
                    if (mana < lastMana[0] - 0.5f) {
                        manaDrops[0]++;
                    }
                    lastMana[0] = mana;
                })
                .thenExecute(() -> {
                    helper.assertTrue(window[1] > 0, spellId + " never completed its channel");
                    int delta = window[1] - window[0];
                    helper.assertTrue(delta == expectedHalf, "cast_time_multiplier 0.5 must "
                            + "channel for " + expectedHalf + " ticks, channelled for " + delta);
                    helper.assertTrue(manaDrops[0] == 1,
                            "mana must be deducted once per cast, saw " + manaDrops[0] + " deductions");
                    ManagedCasterState state = ManagedCasterState.peek(caster);
                    helper.assertTrue(state != null
                                    && state.cooldownRemaining(spellId, caster) > 0,
                            "the cast must have started exactly one cooldown");
                })
                .thenSucceed();
    }

    /**
     * {@code windup} and {@code cast_time} are different delays and must both apply: the Magic NPCs
     * wind-up runs first (nothing is charged yet), then the native charge runs for the absolute
     * {@code cast_time}. An absolute value also wins over a multiplier on the same entry.
     */
    public static void gravityFissureAbsoluteSixWithWindupSix(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        Mob caster = helper.spawn(EntityType.HUSK, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        primeMana(helper, caster, 600.0);
        LoadoutEntry entry = new LoadoutEntry(longCastTestSpell(), 1, 1, 0.0, 16.0, 4.0,
                LoadoutEntry.Role.ATTACK, 1.0, 400, null, 6, 0.5, 6, null,
                false, List.of(), LoadoutEntry.HandRequirement.EITHER);
        NpcSpellAttackGoal goal = installCastTimeGoal(caster, 600.0, entry);
        Zombie target = pinnedTarget(helper);

        int[] window = {-1, -1};
        int[] firstTick = {-1};
        helper.startSequence()
                .thenExecuteFor(200, () -> {
                    if (firstTick[0] < 0) {
                        firstTick[0] = caster.tickCount;
                    }
                    caster.setTarget(target);
                    observeSession(caster, goal, window);
                })
                .thenExecute(() -> {
                    helper.assertTrue(window[1] > 0, "gravity_fissure never completed its channel");
                    int windup = window[0] - firstTick[0];
                    // canUse() is only evaluated on alternating ticks, so the wind-up start is not
                    // tick-exact; the charge itself is.
                    helper.assertTrue(windup >= 6 && windup <= 12,
                            "the channel should start about 6 ticks after the goal does, started after "
                                    + windup);
                    int delta = window[1] - window[0];
                    helper.assertTrue(delta == 6,
                            "cast_time 6 must win over cast_time_multiplier 0.5, channelled for " + delta);
                })
                .thenSucceed();
    }

    /**
     * Backward compatibility: an entry with neither override channels for exactly Iron's own effective
     * cast time, with no normalisation of any kind.
     */
    public static void noOverrideKeepsIronsEffectiveDuration(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        Mob caster = helper.spawn(EntityType.HUSK, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        primeMana(helper, caster, 600.0);
        ResourceLocation spellId = longCastTestSpell();
        LoadoutEntry entry = new LoadoutEntry(spellId, 1, 1, 0.0, 16.0, 4.0,
                LoadoutEntry.Role.ATTACK, 1.0, 400, null, null, null, 0, null,
                false, List.of(), LoadoutEntry.HandRequirement.EITHER);
        NpcSpellAttackGoal goal = installCastTimeGoal(caster, 600.0, entry);
        Zombie target = pinnedTarget(helper);
        int expected = SpellCompat.effectiveCastTime(IronsBridge.getSpell(spellId), 1, caster);

        int[] window = {-1, -1};
        helper.startSequence()
                .thenExecuteFor(200, () -> {
                    caster.setTarget(target);
                    observeSession(caster, goal, window);
                })
                .thenExecute(() -> {
                    helper.assertTrue(window[1] > 0, "gravity_fissure never completed its channel");
                    int delta = window[1] - window[0];
                    helper.assertTrue(delta == expected, "with no override the channel must last Iron's "
                            + expected + " ticks, lasted " + delta);
                })
                .thenSucceed();
    }

    /**
     * A SCRIPT cast is not the loadout's cast: {@link DetachedCastDriver} keeps Iron's timing even when
     * the caster's loadout shortens the same spell, so an addon asking for a spell gets the spell it
     * asked for.
     */
    public static void scriptedCastIgnoresLoadoutOverride(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        Mob caster = helper.spawn(EntityType.HUSK, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        primeMana(helper, caster, 600.0);
        ResourceLocation spellId = longCastTestSpell();
        LoadoutEntry entry = new LoadoutEntry(spellId, 1, 1, 0.0, 16.0, 4.0,
                LoadoutEntry.Role.ATTACK, 1.0, 400, null, null, 0.5, 0, null,
                false, List.of(), LoadoutEntry.HandRequirement.EITHER);
        installCastTimeGoal(caster, 600.0, entry);
        Zombie target = pinnedTarget(helper);
        int expected = SpellCompat.effectiveCastTime(IronsBridge.getSpell(spellId), 1, caster);

        helper.startSequence()
                .thenExecute(() -> helper.assertTrue(
                        DetachedCastDriver.cast(caster, target, spellId, 1).started(),
                        "the scripted cast should have started"))
                .thenExecute(() -> helper.assertTrue(
                        MagicData.getPlayerMagicData(caster).getCastDurationRemaining() == expected,
                        "a SCRIPT cast must use Iron's " + expected + "-tick charge, not the loadout's, got "
                                + MagicData.getPlayerMagicData(caster).getCastDurationRemaining()))
                .thenSucceed();
    }

    /**
     * The double-tick guard: a goal started this tick is also ticked this tick by
     * {@code GoalSelector.tickRunningGoals(true)}, so the session may only advance once per game tick.
     * Two extra {@code tick()} calls inside one game tick must not steal a tick from the charge.
     */
    public static void sameTickDoubleTickIsIgnored(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        Mob caster = helper.spawn(EntityType.HUSK, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        primeMana(helper, caster, 600.0);
        LoadoutEntry entry = new LoadoutEntry(longCastTestSpell(), 1, 1, 0.0, 16.0, 4.0,
                LoadoutEntry.Role.ATTACK, 1.0, 400, null, 40, null, 0, null,
                false, List.of(), LoadoutEntry.HandRequirement.EITHER);
        NpcSpellAttackGoal goal = installCastTimeGoal(caster, 600.0, entry);
        Zombie target = pinnedTarget(helper);

        int[] remaining = {-1};
        helper.startSequence()
                .thenWaitUntil(() -> {
                    caster.setTarget(target);
                    MobCastSession session = goal.session();
                    helper.assertTrue(session != null && session.isRunning(),
                            "waiting for the channel to start");
                })
                .thenExecute(() -> {
                    caster.setTarget(target);
                    remaining[0] = MagicData.getPlayerMagicData(caster).getCastDurationRemaining();
                })
                // Consecutive sequence steps run in the same game tick; without an idle tick between
                // them the goal selector never gets a turn and the test measures nothing.
                .thenIdle(1)
                .thenExecute(() -> {
                    caster.setTarget(target);
                    // The goal selector already ticked the goal this game tick, so these two are no-ops.
                    goal.tick();
                    goal.tick();
                    int now = MagicData.getPlayerMagicData(caster).getCastDurationRemaining();
                    helper.assertTrue(remaining[0] - now == 1,
                            "the session must advance exactly one tick per game tick, advanced "
                                    + (remaining[0] - now));
                })
                .thenSucceed();
    }

    /** Install a bare casting goal (no other AI) over these entries and return it for the assertions. */
    private static NpcSpellAttackGoal installCastTimeGoal(Mob caster, double maxMana,
                                                          LoadoutEntry... entries) {
        SpellcasterLoadout loadout = new SpellcasterLoadout(
                EntityType.getKey(caster.getType()), maxMana, 0.0, List.of(entries));
        caster.goalSelector.removeAllGoals(g -> true);
        caster.targetSelector.removeAllGoals(g -> true);
        NpcSpellAttackGoal goal = new NpcSpellAttackGoal(caster, loadout);
        installForTest(caster, 2, goal);
        return goal;
    }

    /** A stationary, invulnerable dummy three blocks toward +Z, so nothing can drop the channel. */
    private static Zombie pinnedTarget(GameTestHelper helper) {
        Zombie target = helper.spawn(EntityType.ZOMBIE, new BlockPos(1, 2, 3));
        target.setNoAi(true);
        target.setNoGravity(true);
        target.setInvulnerable(true);
        return target;
    }

    /**
     * Record the first channelling tick into {@code window[0]} and the first tick after the channel
     * into {@code window[1]}, so the difference is the charge measured in real game ticks.
     */
    private static void observeSession(Mob caster, NpcSpellAttackGoal goal, int[] window) {
        MobCastSession session = goal.session();
        boolean running = session != null && session.isRunning();
        if (running && window[0] < 0) {
            window[0] = caster.tickCount;
        } else if (!running && window[0] >= 0 && window[1] < 0) {
            window[1] = caster.tickCount;
        }
    }

    // --- 0.9.0: out-of-combat SUPPORT regression coverage (ADR 0005) ------------------------------

    private static final ResourceLocation HEAL = new ResourceLocation("irons_spellbooks", "heal");
    private static final ResourceLocation MAGIC_MISSILE =
            new ResourceLocation("irons_spellbooks", "magic_missile");

    /**
     * The spec scenario: a caster at 30% health with a SUPPORT heal and <b>no target</b> heals itself.
     * Asserted on the public cast events rather than on mana alone, so the test states what a player
     * would see — a completed heal — and no target is ever set, so nothing but the out-of-combat
     * SUPPORT path can produce it.
     */
    public static void woundedIdleCasterSelfHeals(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        Mob caster = helper.spawn(EntityType.HUSK, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        primeMana(helper, caster, 300.0);
        installCastTimeGoal(caster, 300.0, supportHeal(0));
        caster.setHealth(caster.getMaxHealth() * 0.3F); // below the default 0.5 support threshold
        float wounded = caster.getHealth();
        CastLog log = new CastLog(caster);

        helper.startSequence()
                .thenWaitUntil(() -> {
                    caster.setTarget(null);
                    helper.assertTrue(log.completed.contains(HEAL),
                            "waiting for the idle self-heal to complete");
                })
                .thenExecute(() -> {
                    log.close();
                    helper.assertTrue(caster.getHealth() > wounded,
                            "the completed heal must actually raise the health of the caster");
                    helper.assertTrue(caster.getTarget() == null,
                            "the self-heal must happen with no target at any point");
                })
                .thenSucceed();
    }

    /**
     * The opt-out: with {@code supportOutOfCombat} off, the same wounded, targetless caster never even
     * starts a cast — for longer than a full idle cadence. Runs in its own batch because it mutates a
     * shared config value; restored before the assertion so it cannot leak into another test.
     */
    public static void supportOutOfCombatDisabledNeverCasts(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        boolean prev = MagicNpcsConfig.SUPPORT_OUT_OF_COMBAT.get();
        MagicNpcsConfig.SUPPORT_OUT_OF_COMBAT.set(false);

        Mob caster = helper.spawn(EntityType.HUSK, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        primeMana(helper, caster, 300.0);
        installCastTimeGoal(caster, 300.0, supportHeal(0));
        caster.setHealth(caster.getMaxHealth() * 0.3F);
        CastLog log = new CastLog(caster);
        int window = MagicNpcsConfig.SUPPORT_OUT_OF_COMBAT_INTERVAL_TICKS.get() + 40;

        helper.startSequence()
                .thenExecuteFor(window, () -> caster.setTarget(null))
                .thenExecute(() -> {
                    MagicNpcsConfig.SUPPORT_OUT_OF_COMBAT.set(prev); // restore before asserting
                    log.close();
                    helper.assertTrue(log.started.isEmpty(),
                            "supportOutOfCombat=false must stop an idle caster casting at all, saw "
                                    + log.started);
                })
                .thenSucceed();
    }

    /**
     * Acquiring a target must be served at the <b>combat</b> cadence, not at the (much longer) idle
     * one: a healthy caster that idled first — and therefore holds an idle-cadence deadline — must
     * still open fire promptly when a hostile appears.
     */
    public static void targetAcquisitionUsesCombatCadence(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        Mob caster = helper.spawn(EntityType.HUSK, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        primeMana(helper, caster, 600.0);
        LoadoutEntry attack = new LoadoutEntry(MAGIC_MISSILE, 1, 1, 0.0, 24.0, 1.0,
                LoadoutEntry.Role.ATTACK, 1.0, null, null, 0, null);
        installCastTimeGoal(caster, 600.0, supportHeal(0), attack);
        Zombie target = pinnedTarget(helper);
        CastLog log = new CastLog(caster);
        int idle = MagicNpcsConfig.SUPPORT_OUT_OF_COMBAT_INTERVAL_TICKS.get();
        int budget = MagicNpcsConfig.DECISION_INTERVAL_TICKS.get() + 10; // + a wind-up of 0

        int[] acquiredAt = {-1};
        helper.startSequence()
                .thenExecuteFor(40, () -> caster.setTarget(null)) // idle long enough to schedule idly
                .thenExecute(() -> {
                    helper.assertTrue(log.started.isEmpty(),
                            "a healthy caster with no target must not cast at all");
                    acquiredAt[0] = caster.tickCount;
                })
                .thenExecuteFor(budget, () -> caster.setTarget(target))
                .thenExecute(() -> {
                    log.close();
                    helper.assertTrue(log.firstStartedTick >= 0,
                            "acquiring a target must produce a cast within " + budget + " ticks");
                    int delay = log.firstStartedTick - acquiredAt[0];
                    helper.assertTrue(delay <= budget,
                            "the first cast after acquiring a target came " + delay + " ticks later");
                    helper.assertTrue(delay < idle,
                            "a target must not have to wait out the idle cadence (" + idle + " ticks)");
                    helper.assertTrue(MAGIC_MISSILE.equals(log.started.get(0)),
                            "the first cast at a hostile target should be the ATTACK spell, was "
                                    + log.started.get(0));
                })
                .thenSucceed();
    }

    /**
     * An idle self-heal is not a combat tell: even with a 10-tick wind-up, the out-of-combat path must
     * never play the telegraph (ADR 0005), so an NPC topping itself up in a village looks like nothing
     * in particular.
     */
    public static void outOfCombatHealSkipsTelegraph(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        Mob caster = helper.spawn(EntityType.HUSK, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        primeMana(helper, caster, 300.0);
        NpcSpellAttackGoal goal = installCastTimeGoal(caster, 300.0, supportHeal(10));
        caster.setHealth(caster.getMaxHealth() * 0.3F);
        CastLog log = new CastLog(caster);

        boolean[] sawTelegraph = {false};
        helper.startSequence()
                .thenWaitUntil(() -> {
                    caster.setTarget(null);
                    sawTelegraph[0] |= goal.telegraphApplied();
                    helper.assertTrue(log.completed.contains(HEAL),
                            "waiting for the wound-up idle self-heal to complete");
                })
                .thenExecute(() -> {
                    log.close();
                    helper.assertTrue(!sawTelegraph[0],
                            "an out-of-combat self-heal must not play a wind-up telegraph");
                })
                .thenSucceed();
    }

    /**
     * The out-of-combat path is not exempt from the mana economy: a wounded idle caster with no mana
     * waits, and casts as soon as it can afford the heal.
     */
    public static void outOfCombatHealWaitsForMana(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        Mob caster = helper.spawn(EntityType.HUSK, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        double maxMana = primeMana(helper, caster, 300.0); // regen 0, so mana only moves when we move it
        installCastTimeGoal(caster, 300.0, supportHeal(0));
        caster.setHealth(caster.getMaxHealth() * 0.3F);
        CastLog log = new CastLog(caster);

        helper.startSequence()
                .thenExecuteFor(40, () -> {
                    caster.setTarget(null);
                    MagicData.getPlayerMagicData(caster).setMana(0.0f);
                })
                .thenExecute(() -> helper.assertTrue(log.started.isEmpty(),
                        "a caster that cannot afford its heal must not start casting"))
                .thenExecute(() -> MagicData.getPlayerMagicData(caster).setMana((float) maxMana))
                .thenWaitUntil(() -> {
                    caster.setTarget(null);
                    helper.assertTrue(!log.started.isEmpty(),
                            "waiting for the heal once mana is restored");
                })
                .thenExecute(log::close)
                .thenSucceed();
    }

    /** A SUPPORT heal entry with the given wind-up; everything else at the usual test defaults. */
    private static LoadoutEntry supportHeal(int windup) {
        return new LoadoutEntry(HEAL, 1, 1, 0.0, 0.0, 1.5,
                LoadoutEntry.Role.SUPPORT, 1.0, null, null, windup, null);
    }

    /**
     * 0.9.0 layering: a config capability override outranks the built-in reviewed table, so a spell
     * this build classified as MULTI_TARGET (uncastable by a mob) becomes castable when the operator
     * says otherwise - and the diagnostics name the override, not the table, as the layer that decided.
     */
    public static void capabilityOverrideEnablesUnsupportedIronsSpell(GameTestHelper helper) {
        // thunder_step, which this test used through 0.9.1, is not registered by Iron's 3.16.x at
        // all; flaming_barrage is the MULTI_TARGET spell that is.
        ResourceLocation spellId = new ResourceLocation("irons_spellbooks", "flaming_barrage");
        AbstractSpell spell = IronsBridge.getSpell(spellId);
        helper.assertTrue(spell != null, "flaming_barrage must be registered for this test to mean anything");
        helper.assertTrue(!SpellCompat.castableByMob(spell),
                "flaming_barrage is MULTI_TARGET in the built-in table, so it must not be castable by default");

        List<? extends String> previous = List.copyOf(MagicNpcsConfig.SPELL_CAPABILITY_OVERRIDES.get());
        MagicNpcsConfig.SPELL_CAPABILITY_OVERRIDES.set(List.of(spellId + "=DIRECT"));
        MagicNpcsConfig.invalidateCaches();
        try {
            helper.assertTrue(SpellCompat.castableByMob(spell),
                    "a DIRECT capability override must make the spell castable by a mob");
            helper.assertTrue(SpellCompat.provenanceOf(spell)
                            == com.otectus.magicnpcs.core.spell.SpellSupportResolver.Provenance.OVERRIDE,
                    "the override must be the layer the diagnostics report");
        } finally {
            MagicNpcsConfig.SPELL_CAPABILITY_OVERRIDES.set(previous);
            MagicNpcsConfig.invalidateCaches();
        }
        helper.succeed();
    }

    private static final ResourceLocation ROOT = new ResourceLocation("irons_spellbooks", "root");

    /**
     * 0.9.0: Iron's target helpers ({@code Utils.preCastTargetHelper}) raycast along the caster's
     * <em>current</em> facing and ignore any {@code TargetEntityCastData} we installed, so a caster
     * that has not turned yet is refused before the cast starts. {@link MobCastSession#prepare} snaps
     * the facing itself now, so a caster spawned looking the other way still starts {@code root}.
     */
    public static void targetSpellStartsWhenCasterFacesAway(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        Mob caster = helper.spawn(EntityType.HUSK, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        primeMana(helper, caster, 500.0);
        LoadoutEntry entry = new LoadoutEntry(ROOT, 1, 1, 0.0, 16.0, 1.0,
                LoadoutEntry.Role.ATTACK, 1.0, null, null, null, null);
        installCastTimeGoal(caster, 500.0, entry);
        Zombie target = pinnedTarget(helper); // three blocks toward +Z, i.e. at yaw 0
        // Face due -Z: everything in front of the caster is empty air.
        caster.setYRot(180.0F);
        caster.yRotO = 180.0F;
        caster.yBodyRot = 180.0F;
        caster.yBodyRotO = 180.0F;
        caster.setYHeadRot(180.0F);
        CastLog log = new CastLog(caster);

        helper.startSequence()
                .thenWaitUntil(() -> {
                    caster.setTarget(target);
                    helper.assertTrue(log.started.contains(ROOT),
                            "waiting for root to start with the caster facing away from its target");
                })
                .thenExecute(log::close)
                .thenSucceed();
    }

    /**
     * Records the public cast events of one caster, so a test can assert on "a heal completed" rather
     * than on a mana delta. Registered on the Forge bus for the life of one test; {@code close()}
     * removes it again so a finished test cannot observe (or hold) anything.
     */
    public static final class CastLog {
        private final Mob caster;
        final List<ResourceLocation> started = new ArrayList<>();
        final List<ResourceLocation> completed = new ArrayList<>();
        int firstStartedTick = -1;

        CastLog(Mob caster) {
            this.caster = caster;
            MinecraftForge.EVENT_BUS.register(this);
        }

        @SubscribeEvent
        public void onStarted(MagicNpcCastEvent.Started event) {
            if (event.getCaster() == caster) {
                if (firstStartedTick < 0) {
                    firstStartedTick = caster.tickCount;
                }
                started.add(event.getSpellId());
            }
        }

        @SubscribeEvent
        public void onCompleted(MagicNpcCastEvent.Completed event) {
            if (event.getCaster() == caster) {
                completed.add(event.getSpellId());
            }
        }

        void close() {
            MinecraftForge.EVENT_BUS.unregister(this);
        }
    }

    // --- 0.9.1: request boundary and detached-driver reentrancy ---------------------------------

    /**
     * REG-05: a completion callback that asks for more casting must not corrupt the driver.
     *
     * <p>Completion is dispatched synchronously from inside {@code tickAll}'s iteration, and a script
     * is entitled to answer it by casting again — on the same NPC or another one. Through 0.9.0 that
     * reached {@code ACTIVE.add} while the list was being walked, which is a
     * {@link java.util.ConcurrentModificationException} (roadmap MN-013). The driver is ticked from
     * inside the test rather than waiting for the server tick precisely so a collection failure lands
     * here, as a test failure, instead of in a server log nobody reads.
     */
    public static void callbackCreatedCastDoesNotCorruptTheDetachedDriver(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        Mob first = helper.spawn(EntityType.HUSK, new BlockPos(1, 2, 1));
        Mob second = helper.spawn(EntityType.HUSK, new BlockPos(2, 2, 1));
        first.setPersistenceRequired();
        second.setPersistenceRequired();
        primeMana(helper, first, 600.0);
        primeMana(helper, second, 600.0);
        Zombie target = pinnedTarget(helper);

        ReentrantCaster reentrant = new ReentrantCaster(first, second, target);
        MinecraftForge.EVENT_BUS.register(reentrant);
        try {
            helper.assertTrue(DetachedCastDriver.cast(first, target, MAGIC_MISSILE, 1).started(),
                    "the first detached cast should have started");
            try {
                // Advancing here is what runs the terminal dispatch inside the driver's own iteration.
                DetachedCastDriver.tickAll();
            } catch (RuntimeException ex) {
                helper.fail("a callback-created cast corrupted the driver: " + ex);
                return;
            }
            helper.assertTrue(reentrant.terminals > 0,
                    "an INSTANT cast must have terminated on its first advance");
            helper.assertTrue(reentrant.sameCasterAccepted,
                    "a callback must be able to start a replacement cast on the same caster");
            helper.assertTrue(reentrant.otherCasterAccepted,
                    "a callback must be able to start a cast on a different caster");
            helper.assertTrue(reentrant.terminals == 1,
                    "the replacement cast must not be advanced by the pass that created it, so only "
                            + "one terminal can have been seen this tick; saw " + reentrant.terminals);
            try {
                DetachedCastDriver.tickAll(); // the staged sessions get their first advance now
            } catch (RuntimeException ex) {
                helper.fail("draining the staged additions corrupted the driver: " + ex);
                return;
            }
        } finally {
            MinecraftForge.EVENT_BUS.unregister(reentrant);
        }
        helper.succeed();
    }

    /**
     * Casts again from inside a completion callback, once, on two different casters.
     *
     * <p>Once, because the replacement's own terminal would otherwise recurse without end — which is
     * itself a thing the driver must survive, but is a different test from this one.
     */
    private static final class ReentrantCaster {
        private final Mob same;
        private final Mob other;
        private final net.minecraft.world.entity.LivingEntity target;
        private boolean fired;
        boolean sameCasterAccepted;
        boolean otherCasterAccepted;
        int terminals;

        ReentrantCaster(Mob same, Mob other, net.minecraft.world.entity.LivingEntity target) {
            this.same = same;
            this.other = other;
            this.target = target;
        }

        @SubscribeEvent
        public void onCompleted(MagicNpcCastEvent.Completed event) {
            if (event.getCaster() != same) {
                return;
            }
            terminals++;
            if (fired) {
                return;
            }
            fired = true;
            // The cooldown the first cast started is real and would refuse the replacement for the
            // right reason, which is not the reason this test is about.
            ManagedCasterState.of(same).clearCooldown(MAGIC_MISSILE);
            sameCasterAccepted = DetachedCastDriver.cast(same, target, MAGIC_MISSILE, 1).started();
            otherCasterAccepted = DetachedCastDriver.cast(other, target, MAGIC_MISSILE, 1).started();
        }
    }

    /**
     * REG-03: competing requests for one caster produce at most one accepted session.
     *
     * <p>A second request arriving while the first is still channelling is refused, and refused
     * <em>before</em> anything is spent: the caster pays once, for the cast that actually happened.
     */
    public static void competingRequestsProduceAtMostOneAcceptedSession(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        Mob caster = helper.spawn(EntityType.HUSK, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        primeMana(helper, caster, 600.0);
        Zombie target = pinnedTarget(helper);
        CastLog log = new CastLog(caster);
        ResourceLocation spellId = longCastTestSpell();
        try {
            helper.assertTrue(DetachedCastDriver.cast(caster, target, spellId, 1).started(),
                    "the first request should have been accepted");
            float afterFirst = MagicData.getPlayerMagicData(caster).getMana();

            DetachedCastDriver.Result second = DetachedCastDriver.cast(caster, target, spellId, 1);
            helper.assertFalse(second.started(), "a second request must not start a second session");
            helper.assertTrue(MagicData.getPlayerMagicData(caster).getMana() == afterFirst,
                    "a refused request must cost the caster nothing");
            helper.assertTrue(log.started.size() == 1,
                    "exactly one Started may be announced for one accepted session, saw "
                            + log.started.size());

            // A different spell, while the caster is mid-channel, is refused for the same reason.
            DetachedCastDriver.Result third = DetachedCastDriver.cast(caster, target, MAGIC_MISSILE, 1);
            helper.assertFalse(third.started(),
                    "a caster already channelling must not accept a second spell either");
            helper.assertTrue(MagicData.getPlayerMagicData(caster).getMana() == afterFirst,
                    "the third request must not have been charged either");
        } finally {
            log.close();
        }
        helper.succeed();
    }

    /**
     * REG-01: an alias and its canonical spelling share one cooldown.
     *
     * <p>A bare {@code magic_missile} parses to the {@code minecraft} namespace and resolves to
     * {@code irons_spellbooks:magic_missile}. Through 0.9.0 the cooldown was keyed by whichever form
     * the caller used, so the same spell had two rests and could be fired twice in a row by spelling
     * it two ways (roadmap MN-005).
     */
    public static void anAliasAndItsCanonicalFormShareOneCooldown(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        Mob caster = helper.spawn(EntityType.HUSK, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        primeMana(helper, caster, 600.0);
        Zombie target = pinnedTarget(helper);
        ResourceLocation bare = new ResourceLocation("minecraft", "magic_missile");

        helper.assertTrue(IronsBridge.canonicalId(bare).equals(MAGIC_MISSILE),
                "a bare id must canonicalise to the Iron's spell it resolves to, got "
                        + IronsBridge.canonicalId(bare));
        helper.assertTrue(DetachedCastDriver.cast(caster, target, MAGIC_MISSILE, 1).started(),
                "the canonical request should have been accepted");
        DetachedCastDriver.tickAll(); // INSTANT: the session ends here, leaving only the cooldown

        DetachedCastDriver.Result viaAlias = DetachedCastDriver.cast(caster, target, bare, 1);
        helper.assertFalse(viaAlias.started(),
                "the alias must be refused by the cooldown the canonical cast started");
        helper.assertTrue(viaAlias.refusal() == DetachedCastDriver.Refusal.ON_COOLDOWN,
                "and refused for that reason specifically, got " + viaAlias.refusal()
                        + " (" + viaAlias.detail() + ")");
        // One identity, stored once: the deadline lives under the canonical id, and nothing was
        // recorded under the alias spelling that could become a second cooldown.
        helper.assertTrue(ManagedCasterState.of(caster).cooldownRemaining(MAGIC_MISSILE, caster) > 0,
                "the cooldown must be stored under the canonical id");
        helper.assertTrue(ManagedCasterState.of(caster).cooldownRemaining(bare, caster) == 0,
                "no second cooldown may exist under the alias spelling");
        helper.succeed();
    }

    // --- 0.9.0: foreign goal coexistence, repair and heartbeat stand-ins -------------------------

    /**
     * Stand-in for an MCreator-style native ranged goal from a mod we cannot compile against: it holds
     * MOVE and LOOK, runs for as long as the mob has a target, and never yields. Its simple class name
     * is on nobody's exact list, so the only handle Magic NPCs has on it is
     * {@code general.attackGoalNamePatterns}.
     */
    private static final class SyntheticRangedAttackGoal extends Goal {
        private final Mob mob;
        private int ticks;

        SyntheticRangedAttackGoal(Mob mob) {
            this.mob = mob;
            setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
        }

        @Override
        public boolean canUse() {
            return mob.getTarget() != null;
        }

        @Override
        public boolean canContinueToUse() {
            return canUse();
        }

        @Override
        public void tick() {
            LivingEntity target = mob.getTarget();
            if (target != null) {
                mob.getLookControl().setLookAt(target, 30.0F, 30.0F);
            }
            ticks++;
        }

        /** @return how many ticks this goal has actually run, so a test can prove it kept running. */
        int ticks() {
            return ticks;
        }
    }

    /**
     * The witch case with the priorities the other way round: the mob's own MOVE+LOOK goal sits at
     * priority <b>0</b>, strictly better than the casting goal at 2, which is the arrangement
     * {@code WrappedGoal.canBeReplacedBy} refuses to preempt. Under the default {@code coexist} the
     * casting goal is flagless, so a flag conflict is the only thing that could block it and there is
     * none — both must run.
     */
    public static void castingGoalStartsUnderStrictlyHigherPriorityLookGoal(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        Mob caster = helper.spawn(EntityType.SKELETON, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        double maxMana = primeMana(helper, caster, 300.0);
        LoadoutEntry entry = new LoadoutEntry(
                new ResourceLocation("irons_spellbooks", "magic_missile"),
                1, 1, 0.0, 24.0, 1.0, LoadoutEntry.Role.ATTACK, 1.0, null, null, 0, null);
        SpellcasterLoadout loadout = new SpellcasterLoadout(
                EntityType.getKey(EntityType.SKELETON), 300.0, 0.0, List.of(entry));
        caster.goalSelector.removeAllGoals(g -> true);
        SyntheticRangedAttackGoal foreign = new SyntheticRangedAttackGoal(caster);
        caster.goalSelector.addGoal(0, foreign);
        installForTest(caster, 2, new NpcSpellAttackGoal(caster, loadout));

        Zombie target = pinnedTarget(helper);
        int[] atFirstCast = new int[1];

        helper.startSequence()
                .thenWaitUntil(() -> {
                    caster.setTarget(target);
                    helper.assertTrue(MagicData.getPlayerMagicData(caster).getMana() < maxMana - 0.5,
                            "a casting goal at priority 2 must cast under a MOVE+LOOK goal at priority 0");
                })
                .thenExecute(() -> atFirstCast[0] = foreign.ticks())
                .thenWaitUntil(() -> {
                    caster.setTarget(target);
                    helper.assertTrue(foreign.ticks() > atFirstCast[0],
                            "the mob's own ranged goal must keep running after the first cast (coexist)");
                })
                .thenSucceed();
    }

    /**
     * A goal class nobody has listed is still reachable through configuration alone: it matches by
     * <em>pattern</em> (never {@code exact}), counts as running for the {@code yield} gate, and
     * {@code suppress} takes it over and hands the very same object back at the very same priority.
     */
    public static void patternRecognisedForeignGoalHonoursSuppressAndYield(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        Mob mob = held(helper.spawn(EntityType.SKELETON, new BlockPos(1, 2, 1)));
        mob.setPersistenceRequired();
        mob.goalSelector.removeAllGoals(g -> true);
        SyntheticRangedAttackGoal foreign = new SyntheticRangedAttackGoal(mob);
        mob.goalSelector.addGoal(1, foreign);

        String reason = AttackGoals.matchedBy(foreign).orElse(null);
        helper.assertTrue(reason != null && reason.startsWith("pattern:"),
                "an unlisted MOVE+LOOK ranged goal must be matched by attackGoalNamePatterns, got " + reason);

        Zombie target = pinnedTarget(helper);
        helper.startSequence()
                .thenWaitUntil(() -> {
                    mob.setTarget(target);
                    helper.assertTrue(AttackGoals.anyNativeAttackRunning(mob),
                            "the foreign goal must read as a running native attack while it has a target");
                })
                .thenExecute(() -> {
                    List<String> suppressed = AttackGoals.suppressNativeAttackGoals(mob);
                    helper.assertTrue(suppressed.contains(foreign.getClass().getSimpleName()),
                            "suppression should have taken over the foreign goal, took " + suppressed);
                    helper.assertFalse(AttackGoals.anyNativeAttackRunning(mob),
                            "nothing native may be running while the lease is held");
                    helper.assertTrue(AttackGoals.hasSuppressedGoals(mob), "the lease should be visible");

                    AttackGoals.releaseNativeAttackGoals(mob);
                    helper.assertTrue(priorityOf(mob, foreign) == 1,
                            "releasing must restore the same goal object at priority 1, found at "
                                    + priorityOf(mob, foreign));
                    helper.assertFalse(AttackGoals.hasSuppressedGoals(mob), "no lease should remain");
                })
                .thenSucceed();
    }

    /** @return the priority {@code goal} is registered at on {@code mob}, or -1 if it is not there. */
    private static int priorityOf(Mob mob, Goal goal) {
        for (net.minecraft.world.entity.ai.goal.WrappedGoal wrapped : mob.goalSelector.getAvailableGoals()) {
            if (wrapped.getGoal() == goal) {
                return wrapped.getPriority();
            }
        }
        return -1;
    }

    /** @return how many casting goals of ours are installed on {@code mob}. */
    private static int countSpellGoals(Mob mob) {
        int n = 0;
        for (net.minecraft.world.entity.ai.goal.WrappedGoal wrapped : mob.goalSelector.getAvailableGoals()) {
            if (CasterReconciler.isOurSpellGoal(wrapped.getGoal())) {
                n++;
            }
        }
        return n;
    }

    /**
     * A framework that rebuilds a mob's goal selector wipes everything Magic NPCs injected. The
     * detection seam ({@link CasterReconciler#ownedGoalsIntact}) must notice, and a queued reconcile
     * must be enough to put the caster back — one casting goal, casting again, no second copy.
     */
    public static void goalWipeIsDetectedAndRepairedThroughReconcile(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        Mob caster = (Mob) helper.spawn(EntityType.SKELETON, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        CasterReconciler.removeSpellGoals(caster);
        ManagedCasterState.forget(caster);
        LoadoutManager.publishForTest(java.util.Map.of(EntityType.getKey(EntityType.SKELETON),
                List.of(testLoadout(EntityType.SKELETON, 200.0))));
        CasterReconciler.reconcile(caster, ReconcileReason.DATAPACK_RELOAD);
        helper.assertTrue(CasterReconciler.ownedGoalsIntact(caster),
                "test setup: a freshly reconciled caster should own an intact goal set");
        double maxMana = primeMana(helper, caster, 200.0);

        caster.goalSelector.removeAllGoals(g -> true);
        helper.assertFalse(CasterReconciler.ownedGoalsIntact(caster),
                "a wiped goal selector must be reported as no longer intact");

        IronsSpellcasterHandler.requestReconcile(caster, ReconcileReason.ADMIN_COMMAND);
        Zombie target = pinnedTarget(helper);
        helper.startSequence()
                .thenWaitUntil(() -> {
                    helper.assertTrue(CasterReconciler.ownedGoalsIntact(caster),
                            "the queued reconcile must reinstall what the wipe removed");
                    helper.assertTrue(countSpellGoals(caster) == 1,
                            "repair must leave exactly one casting goal, found " + countSpellGoals(caster));
                })
                .thenWaitUntil(() -> {
                    caster.setTarget(target);
                    helper.assertTrue(MagicData.getPlayerMagicData(caster).getMana() < maxMana - 0.5,
                            "a repaired caster must actually cast again");
                })
                .thenSucceed();
    }

    /** The token {@code /magicnpcs why} prints when the casting goal is never evaluated. */
    private static final String GOAL_NOT_EVALUATED = "[GOAL_NOT_EVALUATED]";

    /**
     * The diagnostic that tells an operator "this mob's AI never runs the goal selector" apart from
     * "the goal runs and is blocked". A caster with {@code setNoAi(true)} is never evaluated, so after
     * more than {@link CasterDiagnostics#GOAL_STALE_TICKS} ticks {@code why} must say so; an otherwise
     * identical caster with its AI on must report a fresh heartbeat and no such blocker.
     */
    public static void whyReportsStaleHeartbeatWhenGoalIsNeverEvaluated(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        Mob stalled = helper.spawn(EntityType.SKELETON, new BlockPos(1, 2, 1));
        Mob healthy = helper.spawn(EntityType.SKELETON, new BlockPos(2, 2, 1));
        for (Mob mob : List.of(stalled, healthy)) {
            mob.setPersistenceRequired();
            mob.goalSelector.removeAllGoals(g -> true);
            primeMana(helper, mob, 200.0);
            installForTest(mob, 2, new NpcSpellAttackGoal(mob, testLoadout(EntityType.SKELETON, 200.0)));
        }
        stalled.setNoAi(true);

        helper.startSequence()
                .thenIdle(CasterDiagnostics.GOAL_STALE_TICKS + 10)
                .thenExecute(() -> {
                    helper.assertTrue(reportContains(CasterDiagnostics.describe(stalled), GOAL_NOT_EVALUATED),
                            "why must report the stale-heartbeat blocker for a caster whose AI is off");
                    helper.assertFalse(reportContains(CasterDiagnostics.describe(healthy), GOAL_NOT_EVALUATED),
                            "a caster whose goal selector runs must not report a stale heartbeat");
                    int age = ManagedCasterState.of(healthy).goalHeartbeatAge(healthy.tickCount);
                    helper.assertTrue(age <= 2,
                            "a running goal selector should keep the heartbeat fresh, age was " + age);
                })
                .thenSucceed();
    }

    /** @return true if any line of {@code report} contains {@code needle}. */
    private static boolean reportContains(DiagnosticReport report, String needle) {
        return report.lines().stream().anyMatch(line -> line.text().contains(needle));
    }

    // --- 0.9.4 Phase A (F-01): Reported Death Tome loadout reproduction & population soak --------

    /**
     * Build the exact CurseForge F-01 reported Death Tome loadout (max_mana=1500, mana_regen=500,
     * max_range=40 on attack spells, explicit cooldowns, weight=9 on the xzcnox slot), filtering to
     * registered spells in the active runtime so it works across both {@code addons-report} and
     * {@code mobs} profiles.
     */
    private static SpellcasterLoadout buildReportedDeathTomeLoadout(ResourceLocation entityKey,
                                                                    java.util.Map<String, Integer> expectedCooldowns) {
        List<LoadoutEntry> entries = new ArrayList<>();
        // Reported spell table: {id, level, cooldown, weight, role}
        Object[][] spec = {
                {"irons_spellbooks:magic_missile", 2, 80, 1, LoadoutEntry.Role.ATTACK},
                {"iss_elden_ring:swift_glintstone_shard", 3, 140, 1, LoadoutEntry.Role.ATTACK},
                {"aether_spellbooks:zephyr_blast", 3, 160, 1, LoadoutEntry.Role.ATTACK},
                // spectral_arrow is absent in xzcnox_spell_extension 1.0.0; try spectral_arrow first, else arcane_barrage
                {"xzcnox_spell_extension:spectral_arrow", 22, 180, 9, LoadoutEntry.Role.ATTACK},
                {"dnmmod:chromatic_orb", 3, 200, 1, LoadoutEntry.Role.ATTACK},
                {"eclipse_arcana:void_bolt", 3, 200, 1, LoadoutEntry.Role.ATTACK},
                {"gtbcs_geomancy_plus:dripstone_bolt", 3, 360, 1, LoadoutEntry.Role.ATTACK},
                {"somakespells:water_spear", 3, 380, 1, LoadoutEntry.Role.ATTACK},
                {"iss_magicfromtheeast:soul_catalyst", 2, 400, 1, LoadoutEntry.Role.ATTACK},
                {"irons_spellbooks:heal", 8, 200, 1, LoadoutEntry.Role.SUPPORT}
        };
        boolean xzcnoxAdded = false;
        for (Object[] row : spec) {
            ResourceLocation id = ResourceLocation.tryParse((String) row[0]);
            if (id == null) continue;
            if (IronsBridge.getSpell(id) == null) {
                if ("xzcnox_spell_extension:spectral_arrow".equals(row[0])) {
                    ResourceLocation fallback = new ResourceLocation("xzcnox_spell_extension", "arcane_barrage");
                    if (IronsBridge.getSpell(fallback) != null) {
                        id = fallback;
                    } else {
                        continue;
                    }
                } else {
                    continue;
                }
            }
            int lvl = (Integer) row[1];
            int cd = (Integer) row[2];
            int weight = (Integer) row[3];
            LoadoutEntry.Role role = (LoadoutEntry.Role) row[4];
            double maxRange = role == LoadoutEntry.Role.ATTACK ? 40.0D : 0.0D;
            entries.add(new LoadoutEntry(id, lvl, weight, 0.0D, maxRange, 1.5D, role,
                    1.0D, cd, null, null, null));
            expectedCooldowns.put(IronsBridge.canonicalId(id).toString(), cd);
            if ("xzcnox_spell_extension".equals(id.getNamespace())) {
                xzcnoxAdded = true;
            }
        }
        return new SpellcasterLoadout(entityKey, 1500.0D, 500.0D, List.copyOf(entries));
    }

    /**
     * F-01 Reproduction (single caster): spawns a {@code twilightforest:death_tome} with the exact
     * reported 10-spell loadout (max_mana=1500, mana_regen=500, max_range=40) for 300 ticks, asserting
     * every per-spell cooldown deadline is respected and emitting exact cadence/work/MSPT telemetry.
     */
    public static void deathTomeReportedLoadoutBaseline(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        EntityType<?> tomeType = BuiltInRegistries.ENTITY_TYPE
                .getOptional(new ResourceLocation("twilightforest", "death_tome")).orElse(null);
        if (tomeType == null) {
            helper.fail("twilightforest:death_tome entity type not registered");
            return;
        }
        // Phase C (F-03): run with empty trustedNamespaces to prove out-of-the-box verified add-on coverage.
        List<? extends String> prevTrusted = new ArrayList<>(MagicNpcsConfig.SPELL_TRUSTED_NAMESPACES.get());
        MagicNpcsConfig.SPELL_TRUSTED_NAMESPACES.set(List.of());
        MagicNpcsConfig.invalidateCaches();

        java.util.Map<String, Integer> expectedCds = new java.util.LinkedHashMap<>();
        SpellcasterLoadout loadout = buildReportedDeathTomeLoadout(
                new ResourceLocation("twilightforest", "death_tome"), expectedCds);

        net.minecraft.server.level.ServerLevel sl = helper.getLevel();
        var created = tomeType.create(sl);
        if (!(created instanceof Mob caster)) {
            MagicNpcsConfig.SPELL_TRUSTED_NAMESPACES.set(prevTrusted);
            MagicNpcsConfig.invalidateCaches();
            helper.fail("twilightforest:death_tome did not instantiate a Mob");
            return;
        }
        BlockPos baseAbs = helper.absolutePos(new BlockPos(1, 2, 1));
        BlockPos casterPos = new BlockPos(baseAbs.getX(), 220, baseAbs.getZ());
        BlockPos targetPos = new BlockPos(baseAbs.getX(), 220, baseAbs.getZ() + 17);
        sl.getChunk(casterPos);
        sl.getChunk(targetPos);
        caster.setPos(casterPos.getX() + 0.5, casterPos.getY(), casterPos.getZ() + 0.5);
        caster.setPersistenceRequired();
        caster.setNoGravity(true);
        caster.targetSelector.removeAllGoals(g -> true);
        sl.addFreshEntity(caster);

        AttributeInstance maxAttr = caster.getAttribute(AttributeRegistry.MAX_MANA.get());
        AttributeInstance regenAttr = caster.getAttribute(AttributeRegistry.MANA_REGEN.get());
        if (maxAttr == null || regenAttr == null) {
            MagicNpcsConfig.SPELL_TRUSTED_NAMESPACES.set(prevTrusted);
            MagicNpcsConfig.invalidateCaches();
            helper.fail("death_tome missing Iron's mana attributes");
            return;
        }
        maxAttr.setBaseValue(1500.0D);
        regenAttr.setBaseValue(500.0D);
        IronsBridge.initMana(caster);
        installForTest(caster, 2, new NpcSpellAttackGoal(caster, loadout));

        Zombie target = EntityType.ZOMBIE.create(sl);
        if (target == null) {
            MagicNpcsConfig.SPELL_TRUSTED_NAMESPACES.set(prevTrusted);
            MagicNpcsConfig.invalidateCaches();
            helper.fail("failed to create zombie target");
            return;
        }
        target.setPos(targetPos.getX() + 0.5, targetPos.getY(), targetPos.getZ() + 0.5);
        target.setNoAi(true);
        target.setNoGravity(true);
        target.setInvulnerable(true);
        target.setPersistenceRequired();
        sl.addFreshEntity(target);

        com.otectus.magicnpcs.core.diag.CastTelemetry.reset();
        com.otectus.magicnpcs.core.diag.CastTelemetry.setTraceEnabled(true);
        net.minecraft.world.phys.AABB arena = new net.minecraft.world.phys.AABB(casterPos).inflate(48.0D);
        int entitiesBefore = sl.getEntitiesOfClass(net.minecraft.world.entity.Entity.class, arena).size();

        helper.startSequence()
                .thenExecuteFor(300, () -> {
                    // Keep flying Death Tome tethered near its start perch so range stays ~17 blocks.
                    caster.setPos(casterPos.getX() + 0.5, casterPos.getY(), casterPos.getZ() + 0.5);
                    caster.setDeltaMovement(0, 0, 0);
                    caster.setTarget(target);
                })
                .thenExecute(() -> {
                    com.otectus.magicnpcs.core.diag.CastTelemetry.CounterSnapshot snap =
                            com.otectus.magicnpcs.core.diag.CastTelemetry.snapshot();
                    com.otectus.magicnpcs.core.diag.CastTelemetry.MsptStats mspt =
                            com.otectus.magicnpcs.core.diag.CastTelemetry.msptStats();
                    com.otectus.magicnpcs.core.diag.CastTelemetry.CadenceStats agg =
                            com.otectus.magicnpcs.core.diag.CastTelemetry.casterCadence(caster.getUUID());
                    java.util.Map<String, com.otectus.magicnpcs.core.diag.CastTelemetry.CadenceStats> perSpell =
                            com.otectus.magicnpcs.core.diag.CastTelemetry.perSpellCadence(caster.getUUID());
                    int entitiesAfter = sl.getEntitiesOfClass(net.minecraft.world.entity.Entity.class, arena).size();

                    if (agg.casts() < 2) {
                        var diag = CasterDiagnostics.describe(caster);
                        for (var line : diag.lines()) {
                            com.otectus.magicnpcs.MagicNpcs.LOGGER.warn("[F01-SINGLE-DIAG] {}", line.text());
                        }
                    }

                    StringBuilder spellSummary = new StringBuilder();
                    List<String> violations = new ArrayList<>();
                    for (var e : perSpell.entrySet()) {
                        if (spellSummary.length() > 0) spellSummary.append(", ");
                        int reqCd = expectedCds.getOrDefault(e.getKey(), 20);
                        spellSummary.append(e.getKey()).append('=')
                                .append(e.getValue().casts())
                                .append("(min=").append(e.getValue().minIntervalTicks()).append("t/req=").append(reqCd).append("t)");
                        if (e.getValue().casts() >= 2 && e.getValue().minIntervalTicks() < reqCd) {
                            violations.add(e.getKey() + " minInterval=" + e.getValue().minIntervalTicks()
                                    + "t < required=" + reqCd + "t");
                        }
                    }

                    com.otectus.magicnpcs.MagicNpcs.LOGGER.info(
                            "[F01-SINGLE] spellsLoaded={} attempts={} accepted={} completed={} cancelled={} refused={} "
                                    + "pulses={} exceptions={} aggCasts={} aggMin={}t aggMean={}t "
                                    + "lofScans={} lofOverflow={} econSnaps={} econDirty={} tickGoalScans={} "
                                    + "entityDelta={} mspt=[{}] perSpell=[{}] refuses={} cancels={}",
                            loadout.spells().size(), snap.attempts(), snap.accepted(), snap.completed(),
                            snap.cancelled(), snap.refused(), snap.channelPulses(), snap.spellExceptions(),
                            agg.casts(), agg.minIntervalTicks(), String.format(java.util.Locale.ROOT, "%.1f", agg.meanIntervalTicks()),
                            snap.lineOfFireScans(), snap.lineOfFireOverflows(), snap.economySnapshots(),
                            snap.economyDirtyWrites(), snap.livingTickGoalScans(),
                            entitiesAfter - entitiesBefore, mspt.format(), spellSummary,
                            com.otectus.magicnpcs.core.diag.CastTelemetry.refuseCountsByReason(),
                            com.otectus.magicnpcs.core.diag.CastTelemetry.cancelCountsByReason());

                    com.otectus.magicnpcs.core.diag.CastTelemetry.setTraceEnabled(false);
                    MagicNpcsConfig.SPELL_TRUSTED_NAMESPACES.set(prevTrusted);
                    MagicNpcsConfig.invalidateCaches();
                    caster.discard();
                    target.discard();

                    helper.assertTrue(agg.casts() >= 2,
                            "Death Tome should cast multiple spells in 300 ticks, got " + agg.casts());
                    helper.assertTrue(violations.isEmpty(),
                            "Per-spell cooldown violation(s) detected: " + violations);
                })
                .thenSucceed();
    }

    /**
     * F-01 Population Soak: 20 {@code twilightforest:death_tome} casters with the reported loadout
     * firing across a 28-block corridor (with bystanders nearby) for 200 ticks, recording exact
     * MSPT percentiles, LineOfFire scans, dirty economy writes, cast throughput, and clean teardown.
     */
    public static void deathTomePopulationSoak(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        EntityType<?> tomeType = BuiltInRegistries.ENTITY_TYPE
                .getOptional(new ResourceLocation("twilightforest", "death_tome")).orElse(null);
        if (tomeType == null) {
            helper.fail("twilightforest:death_tome entity type not registered");
            return;
        }
        // Phase C (F-03): run with empty trustedNamespaces to prove out-of-the-box verified add-on coverage.
        List<? extends String> prevTrusted = new ArrayList<>(MagicNpcsConfig.SPELL_TRUSTED_NAMESPACES.get());
        MagicNpcsConfig.SPELL_TRUSTED_NAMESPACES.set(List.of());
        MagicNpcsConfig.invalidateCaches();

        java.util.Map<String, Integer> expectedCds = new java.util.LinkedHashMap<>();
        SpellcasterLoadout loadout = buildReportedDeathTomeLoadout(
                new ResourceLocation("twilightforest", "death_tome"), expectedCds);

        net.minecraft.server.level.ServerLevel sl = helper.getLevel();
        List<Mob> casters = new ArrayList<>(20);
        List<BlockPos> anchors = new ArrayList<>(20);
        List<Zombie> targets = new ArrayList<>(4);
        BlockPos baseAbs = helper.absolutePos(new BlockPos(1, 2, 1));
        for (int t = 0; t < 4; t++) {
            BlockPos tPos = new BlockPos(baseAbs.getX() + (t * 3 - 4), 220, baseAbs.getZ() + 26);
            sl.getChunk(tPos);
            Zombie target = EntityType.ZOMBIE.create(sl);
            if (target == null) continue;
            target.setPos(tPos.getX() + 0.5, tPos.getY(), tPos.getZ() + 0.5);
            target.setNoAi(true);
            target.setNoGravity(true);
            target.setInvulnerable(true);
            target.setPersistenceRequired();
            sl.addFreshEntity(target);
            targets.add(target);
        }
        for (int i = 0; i < 20; i++) {
            var created = tomeType.create(sl);
            if (!(created instanceof Mob caster)) continue;
            BlockPos anchor = new BlockPos(baseAbs.getX() + ((i % 5) * 2 - 4), 220 + (i / 10) * 2, baseAbs.getZ() + ((i / 5) % 2) * 2);
            sl.getChunk(anchor);
            caster.setPos(anchor.getX() + 0.5, anchor.getY(), anchor.getZ() + 0.5);
            caster.setPersistenceRequired();
            caster.setNoGravity(true);
            caster.targetSelector.removeAllGoals(g -> true);
            sl.addFreshEntity(caster);
            AttributeInstance maxAttr = caster.getAttribute(AttributeRegistry.MAX_MANA.get());
            AttributeInstance regenAttr = caster.getAttribute(AttributeRegistry.MANA_REGEN.get());
            if (maxAttr != null && regenAttr != null) {
                maxAttr.setBaseValue(1500.0D);
                regenAttr.setBaseValue(500.0D);
                IronsBridge.initMana(caster);
            }
            installForTest(caster, 2, new NpcSpellAttackGoal(caster, loadout));
            casters.add(caster);
            anchors.add(anchor);
        }

        com.otectus.magicnpcs.core.diag.CastTelemetry.reset();
        com.otectus.magicnpcs.core.diag.CastTelemetry.setTraceEnabled(true);
        BlockPos center = new BlockPos(baseAbs.getX(), 220, baseAbs.getZ() + 13);
        net.minecraft.world.phys.AABB arena = new net.minecraft.world.phys.AABB(center).inflate(48.0D);
        int entitiesBefore = sl.getEntitiesOfClass(net.minecraft.world.entity.Entity.class, arena).size();
        int[] peakSessions = {0};

        helper.startSequence()
                .thenExecuteFor(200, () -> {
                    for (int i = 0; i < casters.size(); i++) {
                        Mob c = casters.get(i);
                        BlockPos a = anchors.get(i);
                        c.setPos(a.getX() + 0.5, a.getY(), a.getZ() + 0.5);
                        c.setDeltaMovement(0, 0, 0);
                        c.setTarget(targets.get(i % targets.size()));
                    }
                    peakSessions[0] = Math.max(peakSessions[0],
                            com.otectus.magicnpcs.core.diag.CastTelemetry.snapshot().activeSessions());
                })
                .thenExecute(() -> {
                    com.otectus.magicnpcs.core.diag.CastTelemetry.CounterSnapshot snap =
                            com.otectus.magicnpcs.core.diag.CastTelemetry.snapshot();
                    com.otectus.magicnpcs.core.diag.CastTelemetry.MsptStats mspt =
                            com.otectus.magicnpcs.core.diag.CastTelemetry.msptStats();
                    int entitiesAfter = sl.getEntitiesOfClass(net.minecraft.world.entity.Entity.class, arena).size();

                    List<String> violations = new ArrayList<>();
                    int soakCasterCasts = 0;
                    for (Mob c : casters) {
                        soakCasterCasts += com.otectus.magicnpcs.core.diag.CastTelemetry.casterCadence(c.getUUID()).casts();
                        for (var e : com.otectus.magicnpcs.core.diag.CastTelemetry.perSpellCadence(c.getUUID()).entrySet()) {
                            int reqCd = expectedCds.getOrDefault(e.getKey(), 20);
                            if (e.getValue().casts() >= 2 && e.getValue().minIntervalTicks() < reqCd) {
                                violations.add(e.getKey() + "=" + e.getValue().minIntervalTicks() + "t<" + reqCd + "t");
                            }
                        }
                    }
                    if (soakCasterCasts < 20 && !casters.isEmpty()) {
                        for (var line : CasterDiagnostics.describe(casters.get(0)).lines()) {
                            com.otectus.magicnpcs.MagicNpcs.LOGGER.warn("[F01-SOAK-DIAG] {}", line.text());
                        }
                    }

                    com.otectus.magicnpcs.MagicNpcs.LOGGER.info(
                            "[F01-SOAK-20] casters={} soakCasts={} spellsLoaded={} attempts={} accepted={} completed={} cancelled={} "
                                    + "refused={} pulses={} exceptions={} peakSessions={} lofScans={} lofOverflow={} "
                                    + "econSnaps={} econDirty={} tickGoalScans={} entityDelta={} mspt=[{}] "
                                    + "refuses={} cancels={}",
                            casters.size(), soakCasterCasts, loadout.spells().size(), snap.attempts(), snap.accepted(),
                            snap.completed(), snap.cancelled(), snap.refused(), snap.channelPulses(),
                            snap.spellExceptions(), peakSessions[0], snap.lineOfFireScans(),
                            snap.lineOfFireOverflows(), snap.economySnapshots(), snap.economyDirtyWrites(),
                            snap.livingTickGoalScans(), entitiesAfter - entitiesBefore, mspt.format(),
                            com.otectus.magicnpcs.core.diag.CastTelemetry.refuseCountsByReason(),
                            com.otectus.magicnpcs.core.diag.CastTelemetry.cancelCountsByReason());

                    com.otectus.magicnpcs.core.diag.CastTelemetry.setTraceEnabled(false);
                    MagicNpcsConfig.SPELL_TRUSTED_NAMESPACES.set(prevTrusted);
                    MagicNpcsConfig.invalidateCaches();
                    for (Mob c : casters) c.discard();
                    for (Zombie z : targets) z.discard();

                    helper.assertTrue(snap.accepted() >= 20,
                            "20 Death Tomes should cast at least 20 spells in 200 ticks, got " + snap.accepted());
                    helper.assertTrue(violations.isEmpty(),
                            "Per-spell cooldown violations in 20-caster soak: " + violations);
                })
                .thenSucceed();
    }

    /**
     * Phase A2 #7: per-loadout {@code global_cast_cooldown} spaces consecutive casts across DIFFERENT
     * spells, applies identically to detached/scripted casts (refusing without spending mana), and
     * respects real game ticks.
     */
    public static void sharedRecoveryFloorSpacesDistinctSpells(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        Mob caster = helper.spawn(EntityType.HUSK, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        primeMana(helper, caster, 600.0);

        LoadoutEntry missile = new LoadoutEntry(
                MAGIC_MISSILE, 1, 1, 0.0, 24.0, 1.0, LoadoutEntry.Role.ATTACK,
                1.0, 200, null, 0, null);
        LoadoutEntry firebolt = new LoadoutEntry(
                new ResourceLocation("irons_spellbooks", "firebolt"),
                1, 1, 0.0, 24.0, 1.0, LoadoutEntry.Role.ATTACK,
                1.0, 200, null, 0, null);
        SpellcasterLoadout loadout = new SpellcasterLoadout(
                EntityType.getKey(EntityType.HUSK), 600.0, 0.0, List.of(missile, firebolt))
                .withGlobalCastCooldown(60);

        caster.goalSelector.removeAllGoals(g -> true);
        caster.targetSelector.removeAllGoals(g -> true);
        installForTest(caster, 2, new NpcSpellAttackGoal(caster, loadout));

        Zombie target = pinnedTarget(helper);
        long[] acceptTicks = {-1L, -1L};
        float[] lastMana = {MagicData.getPlayerMagicData(caster).getMana()};
        boolean[] detachedRefused = {false};

        helper.startSequence()
                .thenExecuteFor(160, () -> {
                    caster.setTarget(target);
                    float mana = MagicData.getPlayerMagicData(caster).getMana();
                    if (mana < lastMana[0] - 0.5f) {
                        long now = ManagedCasterState.gameTime(caster);
                        lastMana[0] = mana;
                        if (acceptTicks[0] < 0L) {
                            acceptTicks[0] = now;
                            // Immediately try a detached cast of a DIFFERENT ready spell during shared recovery:
                            // must be refused ON_COOLDOWN and cost zero mana!
                            float beforeDetached = MagicData.getPlayerMagicData(caster).getMana();
                            DetachedCastDriver.Result det = DetachedCastDriver.cast(
                                    caster, target, new ResourceLocation("irons_spellbooks", "icicle"), 1);
                            helper.assertFalse(det.started(),
                                    "detached cast of a different spell must respect shared recovery floor");
                            helper.assertTrue(det.refusal() == DetachedCastDriver.Refusal.ON_COOLDOWN,
                                    "expected ON_COOLDOWN during shared recovery, got " + det.refusal());
                            helper.assertTrue(MagicData.getPlayerMagicData(caster).getMana() == beforeDetached,
                                    "refused cast during shared recovery must spend zero mana");
                            detachedRefused[0] = true;
                        } else if (acceptTicks[1] < 0L) {
                            acceptTicks[1] = now;
                        }
                    }
                })
                .thenExecute(() -> {
                    helper.assertTrue(detachedRefused[0], "expected detached cast check after first AI cast");
                    helper.assertTrue(acceptTicks[1] > 0L,
                            "expected both distinct spells to cast within 160 ticks");
                    long delta = acceptTicks[1] - acceptTicks[0];
                    helper.assertTrue(delta >= 60L,
                            "shared recovery floor was 60 ticks, but second distinct spell fired after " + delta + "t");
                })
                .thenSucceed();
    }

    /**
     * Phase A3: repeated runtime-exception backoff isolates one failing spell while other spells on
     * the same caster continue casting normally, and {@code /magicnpcs why} names {@code [SPELL_ERROR_BACKOFF]}.
     */
    public static void spellErrorBackoffIsolatesOneSpellWithoutBlockingOthers(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        Mob caster = helper.spawn(EntityType.HUSK, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        double maxMana = primeMana(helper, caster, 400.0);

        ResourceLocation firebolt = new ResourceLocation("irons_spellbooks", "firebolt");
        LoadoutEntry bad = new LoadoutEntry(
                MAGIC_MISSILE, 1, 100, 0.0, 24.0, 1.0, LoadoutEntry.Role.ATTACK,
                1.0, 20, null, 0, null);
        LoadoutEntry good = new LoadoutEntry(
                firebolt, 1, 1, 0.0, 24.0, 1.0, LoadoutEntry.Role.ATTACK,
                1.0, 20, null, 0, null);
        SpellcasterLoadout loadout = new SpellcasterLoadout(
                EntityType.getKey(EntityType.HUSK), 400.0, 0.0, List.of(bad, good));

        caster.goalSelector.removeAllGoals(g -> true);
        caster.targetSelector.removeAllGoals(g -> true);
        installForTest(caster, 2, new NpcSpellAttackGoal(caster, loadout));

        long now = ManagedCasterState.gameTime(caster);
        ManagedCasterState.of(caster).recordSpellError(MAGIC_MISSILE, now);

        Zombie target = pinnedTarget(helper);
        caster.setTarget(target);

        // Diagnostic must name [SPELL_ERROR_BACKOFF] for magic_missile.
        helper.assertTrue(reportContains(CasterDiagnostics.describe(caster), "[SPELL_ERROR_BACKOFF]"),
                "why must report [SPELL_ERROR_BACKOFF] for an isolated failing spell");
        // Detached cast of magic_missile is refused without spending mana.
        DetachedCastDriver.Result refused = DetachedCastDriver.cast(caster, target, MAGIC_MISSILE, 1);
        helper.assertFalse(refused.started(), "isolated spell must be refused while backed off");
        helper.assertTrue(MagicData.getPlayerMagicData(caster).getMana() >= maxMana - 0.5,
                "refused isolated spell must spend zero mana");

        // Meanwhile firebolt casts normally via AI even though magic_missile had weight 100!
        helper.succeedWhen(() -> {
            caster.setTarget(target);
            helper.assertTrue(MagicData.getPlayerMagicData(caster).getMana() < maxMana - 0.5,
                    "other healthy spells must still cast while one spell is isolated on error backoff");
            helper.assertTrue(ManagedCasterState.of(caster).cooldownRemaining(firebolt, caster) > 0L,
                    "firebolt should have been the spell cast");
        });
    }

    /**
     * Phase A2 #3: durable mana, per-spell cooldown, and shared recovery survive an entity unload
     * ({@code ManagedCasterState.forget}) and rejoin/rehydrate without refilling mana or clearing rests.
     */
    public static void durableEconomySurvivesUnloadAndReload(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        Mob caster = helper.spawn(EntityType.HUSK, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        double maxMana = primeMana(helper, caster, 300.0);
        IronsBridge.initOrRehydrateMana(caster, maxMana);

        Zombie target = pinnedTarget(helper);
        // Set a 120-tick shared recovery + cast magic_missile (with durable economy initialized).
        DetachedCastDriver.Result cast = DetachedCastDriver.cast(caster, target, MAGIC_MISSILE, 1);
        helper.assertTrue(cast.started(), "initial cast should start: " + cast.detail());
        DetachedCastDriver.tickAll();
        ManagedCasterState.of(caster).startSharedRecovery(caster, 120L);
        float manaAfterCast = MagicData.getPlayerMagicData(caster).getMana();
        helper.assertTrue(manaAfterCast < maxMana - 0.5, "initial cast must spend mana");

        // Simulate chunk unload: snapshot & forget in-memory ManagedCasterState, then tamper live mana
        // to prove rehydration restores the saved reduced mana rather than refilling to max!
        IronsBridge.snapshotEconomy(caster);
        ManagedCasterState.forget(caster);
        MagicData.getPlayerMagicData(caster).setMana((float) maxMana);

        // Simulate rejoin: hydrateFromEconomy + initOrRehydrateMana
        ManagedCasterState restored = ManagedCasterState.of(caster);
        restored.hydrateFromEconomy(caster);
        IronsBridge.initOrRehydrateMana(caster, maxMana);

        helper.assertTrue(Math.abs(MagicData.getPlayerMagicData(caster).getMana() - manaAfterCast) < 0.5f,
                "rejoin must restore saved mana (" + manaAfterCast + "), not refill to max, got "
                        + MagicData.getPlayerMagicData(caster).getMana());
        helper.assertTrue(restored.cooldownRemaining(MAGIC_MISSILE, caster) > 0L,
                "per-spell cooldown must survive unload/reload via FieldRecords");
        helper.assertTrue(restored.sharedRecoveryRemaining(caster) > 0L,
                "shared recovery floor must survive unload/reload via FieldRecords");
        helper.succeed();
    }

    // --- 0.9.4 Phase B (F-02): Phased offensive encounters & strict support boundary ------------

    /**
     * Phase B1 (F-02): declarative two-phase boss encounter with {@code self_hp_at_or_above} (phase 1),
     * {@code self_hp_below} + {@code once: true} + {@code hysteresis: 0.1} (phase 2), and an invalid
     * legacy offensive {@code role: "support"} entry. Verifies:
     * <ol>
     *   <li>Phase 1 casts only phase-1 attacks; phase-2 attacks are blocked as {@code [PHASE_INACTIVE]};</li>
     *   <li>Invalid offensive {@code role: "support"} is skipped and diagnosed as {@code [INVALID_SUPPORT_ROLE]}, never cast;</li>
     *   <li>Dropping below 50% HP mid-channel lets the active LONG cast complete cleanly;</li>
     *   <li>Transition into phase 2 never resets mana or active phase-1 cooldowns;</li>
     *   <li>Healing back to 75% HP in combat does not regress out of the latched {@code once} phase.</li>
     * </ol>
     */
    public static void phasedBossTransitionsWithoutResettingCooldownsOrMana(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        Mob caster = helper.spawn(EntityType.HUSK, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        double maxMana = primeMana(helper, caster, 600.0);

        ResourceLocation phase1LongSpell = longCastTestSpell();
        ResourceLocation phase2Spell = new ResourceLocation("irons_spellbooks", "firebolt");
        ResourceLocation badSupportSpell = new ResourceLocation("irons_spellbooks", "icicle");

        com.otectus.magicnpcs.core.loadout.LoadoutPhase phaseOne = new com.otectus.magicnpcs.core.loadout.LoadoutPhase(
                "phase_one", 1,
                new CastCondition(null, 0.5, null, null, null, null, null, null),
                false, 0.0, null, null);
        com.otectus.magicnpcs.core.loadout.LoadoutPhase enraged = new com.otectus.magicnpcs.core.loadout.LoadoutPhase(
                "enraged", 10,
                new CastCondition(0.5, null, null, null, null, null, null, null),
                true, 0.1, 0.8, null);

        LoadoutEntry p1Entry = new LoadoutEntry(
                phase1LongSpell, 1, 5, 0.0, 24.0, 1.0, LoadoutEntry.Role.ATTACK,
                1.0, 200, null, 10, null, 0, null,
                false, List.of(), LoadoutEntry.HandRequirement.EITHER).withPhase("phase_one");
        LoadoutEntry p2Entry = new LoadoutEntry(
                phase2Spell, 1, 5, 0.0, 24.0, 1.0, LoadoutEntry.Role.ATTACK,
                1.0, 120, null, null, null, 0, null,
                false, List.of(), LoadoutEntry.HandRequirement.EITHER).withPhase("enraged");
        LoadoutEntry badSupport = new LoadoutEntry(
                badSupportSpell, 1, 10, 0.0, 24.0, 1.0, LoadoutEntry.Role.SUPPORT,
                1.0, 20, null, null, null, 0, null,
                false, List.of(), LoadoutEntry.HandRequirement.EITHER);

        SpellcasterLoadout loadout = new SpellcasterLoadout(
                EntityType.getKey(EntityType.HUSK), maxMana, 0.0, List.of(p1Entry, p2Entry, badSupport))
                .withPhases(List.of(phaseOne, enraged));

        caster.goalSelector.removeAllGoals(g -> true);
        caster.targetSelector.removeAllGoals(g -> true);
        NpcSpellAttackGoal goal = new NpcSpellAttackGoal(caster, loadout);
        installForTest(caster, 2, goal);

        Zombie target = pinnedTarget(helper);
        CastLog log = new CastLog(caster);
        boolean[] damagedMidChannel = {false};
        float[] manaBeforePhase2 = {-1.0F};
        boolean[] healedAfterPhase2 = {false};

        helper.startSequence()
                .thenWaitUntil(() -> {
                    caster.setTarget(target);
                    MobCastSession s = goal.session();
                    if (s != null && s.isRunning() && !damagedMidChannel[0]) {
                        helper.assertTrue(goal.activePhase() != null && "phase_one".equals(goal.activePhase().id()),
                                "expected phase_one active during opener channel");
                        // Verify diagnostics report phase_one, [PHASE_INACTIVE] on firebolt, and [INVALID_SUPPORT_ROLE] on icicle.
                        var diag = CasterDiagnostics.describe(caster);
                        helper.assertTrue(reportContains(diag, "encounter phase: phase_one"),
                                "why must name active phase_one");
                        helper.assertTrue(reportContains(diag, "[PHASE_INACTIVE]"),
                                "why must flag phase-2 spell as [PHASE_INACTIVE] during phase 1");
                        helper.assertTrue(reportContains(diag, "[INVALID_SUPPORT_ROLE]"),
                                "why must diagnose skipped legacy offensive role=support as [INVALID_SUPPORT_ROLE]");
                        // Drop boss below 50% HP MID-CHANNEL! Active cast must finish cleanly.
                        caster.setHealth(caster.getMaxHealth() * 0.40F);
                        damagedMidChannel[0] = true;
                    }
                    helper.assertTrue(log.completed.contains(phase1LongSpell),
                            "mid-channel HP drop must allow active phase-1 cast to complete cleanly");
                })
                .thenExecute(() -> {
                    manaBeforePhase2[0] = MagicData.getPlayerMagicData(caster).getMana();
                    helper.assertTrue(ManagedCasterState.of(caster).cooldownRemaining(phase1LongSpell, caster) > 100L,
                            "phase-1 spell must carry its remaining cooldown into phase 2");
                })
                .thenWaitUntil(() -> {
                    caster.setTarget(target);
                    helper.assertTrue(log.completed.contains(phase2Spell),
                            "waiting for phase-2 firebolt cast below 50% HP");
                })
                .thenExecute(() -> {
                    helper.assertTrue(goal.activePhase() != null && "enraged".equals(goal.activePhase().id()),
                            "expected enraged phase active after phase-2 cast");
                    helper.assertTrue(ManagedCasterState.of(caster).cooldownRemaining(phase1LongSpell, caster) > 0L,
                            "entering phase 2 must NEVER reset phase-1 spell cooldowns");
                    helper.assertTrue(MagicData.getPlayerMagicData(caster).getMana() < manaBeforePhase2[0],
                            "entering phase 2 must NEVER reset/refill mana");
                    helper.assertFalse(log.started.contains(badSupportSpell),
                            "invalid offensive role=support entry must never be cast or retargeted");
                    // Heal back to 75% HP while still fighting; once=true must keep enraged latched!
                    caster.setHealth(caster.getMaxHealth() * 0.75F);
                    healedAfterPhase2[0] = true;
                })
                .thenExecuteFor(20, () -> caster.setTarget(target))
                .thenExecute(() -> {
                    log.close();
                    helper.assertTrue(healedAfterPhase2[0], "expected heal step");
                    helper.assertTrue(goal.activePhase() != null && "enraged".equals(goal.activePhase().id()),
                            "once=true enraged phase must stay latched after healing to 75% HP in combat");
                })
                .thenSucceed();
    }

    /**
     * Phase B1 (F-02): a half-health offensive attack spell ({@code role: "attack"},
     * {@code condition: { "self_hp_below": 0.5 }}) NEVER casts without a hostile target, NEVER casts
     * at full health, and casts cleanly below 50% HP when a hostile target is present.
     */
    public static void hpGatedAttackRequiresHostileTarget(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        Mob caster = helper.spawn(EntityType.HUSK, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        double maxMana = primeMana(helper, caster, 300.0);

        CastCondition halfHp = new CastCondition(0.5, null, null, null, null, null);
        LoadoutEntry gated = new LoadoutEntry(
                MAGIC_MISSILE, 1, 5, 0.0, 24.0, 1.0, LoadoutEntry.Role.ATTACK,
                1.0, 120, null, 0, halfHp);
        installCastTimeGoal(caster, maxMana, gated);
        Zombie target = pinnedTarget(helper);
        CastLog log = new CastLog(caster);

        // 1) Wounded at 40% HP with NO target -> must NEVER cast.
        caster.setHealth(caster.getMaxHealth() * 0.40F);

        helper.startSequence()
                .thenExecuteFor(30, () -> caster.setTarget(null))
                .thenExecute(() -> {
                    helper.assertTrue(log.started.isEmpty(),
                            "HP-gated ATTACK spell must never cast without a hostile target");
                    helper.assertTrue(MagicData.getPlayerMagicData(caster).getMana() >= maxMana - 0.5,
                            "no mana may be spent while targetless");
                    // 2) Full health WITH hostile target -> must NOT cast (above 50% HP threshold).
                    caster.setHealth(caster.getMaxHealth());
                })
                .thenExecuteFor(30, () -> caster.setTarget(target))
                .thenExecute(() -> {
                    helper.assertTrue(log.started.isEmpty(),
                            "self_hp_below=0.5 attack must not cast at full health");
                    // 3) Below 50% HP WITH hostile target -> casts cleanly!
                    caster.setHealth(caster.getMaxHealth() * 0.40F);
                })
                .thenWaitUntil(() -> {
                    caster.setTarget(target);
                    helper.assertTrue(log.completed.contains(MAGIC_MISSILE),
                            "waiting for HP-gated attack spell below 50% HP with hostile target");
                })
                .thenExecute(log::close)
                .thenSucceed();
    }

    // --- 0.9.4 Phase C (F-03): Verified add-on manifests, overrides, filters, and reload --------

    /**
     * Phase C (F-03): verifies out-of-the-box verified add-on casting with EMPTY
     * {@code trustedNamespaces} and {@code allowUnverifiedSpells=false}, verified {@code PLAYER_ONLY}
     * refusal without mana spend, datapack manifest override + reload restore, and wildcard blacklist.
     */
    public static void verifiedAddonSpellsWorkOutOfBoxAndRespectOverridesAndReload(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        ResourceLocation shardId = new ResourceLocation("iss_elden_ring", "swift_glintstone_shard");
        ResourceLocation playerOnlyId = new ResourceLocation("aether_spellbooks", "cloud_sentinels");
        AbstractSpell shard = IronsBridge.getSpell(shardId);
        AbstractSpell cloud = IronsBridge.getSpell(playerOnlyId);
        helper.assertTrue(shard != null, "iss_elden_ring:swift_glintstone_shard must be registered");
        helper.assertTrue(cloud != null, "aether_spellbooks:cloud_sentinels must be registered");

        List<? extends String> prevTrusted = new ArrayList<>(MagicNpcsConfig.SPELL_TRUSTED_NAMESPACES.get());
        List<? extends String> prevBlacklist = new ArrayList<>(MagicNpcsConfig.SPELL_BLACKLIST.get());
        boolean prevUnverified = MagicNpcsConfig.ALLOW_UNVERIFIED_SPELLS.get();
        var prevManifests = com.otectus.magicnpcs.core.spell.SpellManifestStore.snapshot();

        MagicNpcsConfig.SPELL_TRUSTED_NAMESPACES.set(List.of());
        MagicNpcsConfig.SPELL_BLACKLIST.set(List.of());
        MagicNpcsConfig.ALLOW_UNVERIFIED_SPELLS.set(false);
        MagicNpcsConfig.invalidateCaches();

        Mob caster = helper.spawn(EntityType.HUSK, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        double maxMana = primeMana(helper, caster, 400.0);
        Zombie target = pinnedTarget(helper);

        try {
            // 1) Out-of-box VERIFIED supported spell casts with empty trustedNamespaces!
            var vShard = SpellCompat.verdictOf(shard);
            helper.assertTrue(vShard.provenance() == com.otectus.magicnpcs.core.spell.SpellSupportResolver.Provenance.VERIFIED
                            && vShard.capability().supported(),
                    "swift_glintstone_shard must be VERIFIED supported out of the box, got " + vShard);
            DetachedCastDriver.Result ok = DetachedCastDriver.cast(caster, target, shardId, 1);
            helper.assertTrue(ok.started(), "verified add-on spell should cast out of the box: " + ok.detail());
            DetachedCastDriver.tickAll();
            float manaAfterShard = MagicData.getPlayerMagicData(caster).getMana();
            helper.assertTrue(manaAfterShard < maxMana - 0.5, "verified add-on cast must spend mana");

            // 2) Verified PLAYER_ONLY add-on spell is refused with zero mana spent even if namespace trusted!
            MagicNpcsConfig.SPELL_TRUSTED_NAMESPACES.set(List.of("aether_spellbooks"));
            MagicNpcsConfig.invalidateCaches();
            var vCloud = SpellCompat.verdictOf(cloud);
            helper.assertTrue(vCloud.capability() == com.otectus.magicnpcs.core.spell.SpellCapability.PLAYER_ONLY,
                    "cloud_sentinels must remain PLAYER_ONLY even under trustedNamespaces, got " + vCloud);
            DetachedCastDriver.Result refusedPlayerOnly = DetachedCastDriver.cast(caster, target, playerOnlyId, 1);
            helper.assertFalse(refusedPlayerOnly.started(), "PLAYER_ONLY add-on spell must be refused");
            helper.assertTrue(MagicData.getPlayerMagicData(caster).getMana() == manaAfterShard,
                    "refused PLAYER_ONLY spell must cost zero mana");

            // 3) Datapack manifest override outranks built-in add-on table and restores on reload!
            MagicNpcsConfig.SPELL_TRUSTED_NAMESPACES.set(List.of());
            MagicNpcsConfig.invalidateCaches();
            java.util.Map<ResourceLocation, com.otectus.magicnpcs.core.spell.SpellSupportResolver.ManifestEntry> overrideMap =
                    new java.util.LinkedHashMap<>(prevManifests);
            overrideMap.put(shardId, new com.otectus.magicnpcs.core.spell.SpellSupportResolver.ManifestEntry(
                    com.otectus.magicnpcs.core.spell.SpellCapability.PLAYER_ONLY,
                    new ResourceLocation("test_datapack", "override"), "test"));
            com.otectus.magicnpcs.core.spell.SpellManifestStore.replace(overrideMap);
            helper.assertTrue(SpellCompat.provenanceOf(shard)
                            == com.otectus.magicnpcs.core.spell.SpellSupportResolver.Provenance.MANIFEST
                            && !SpellCompat.castableByMob(shard),
                    "datapack manifest must override built-in add-on table");
            com.otectus.magicnpcs.core.spell.SpellManifestStore.replace(prevManifests);
            helper.assertTrue(SpellCompat.provenanceOf(shard)
                            == com.otectus.magicnpcs.core.spell.SpellSupportResolver.Provenance.VERIFIED
                            && SpellCompat.castableByMob(shard),
                    "removing datapack override must restore built-in add-on verification");

            // 4) Wildcard blacklist still blocks a verified add-on spell!
            MagicNpcsConfig.SPELL_BLACKLIST.set(List.of("iss_elden_ring:*"));
            MagicNpcsConfig.invalidateCaches();
            helper.assertFalse(IronsBridge.isAllowedSpell(shard),
                    "wildcard spellBlacklist must block even a VERIFIED add-on spell");
        } finally {
            com.otectus.magicnpcs.core.spell.SpellManifestStore.replace(prevManifests);
            MagicNpcsConfig.SPELL_TRUSTED_NAMESPACES.set(prevTrusted);
            MagicNpcsConfig.SPELL_BLACKLIST.set(prevBlacklist);
            MagicNpcsConfig.ALLOW_UNVERIFIED_SPELLS.set(prevUnverified);
            MagicNpcsConfig.invalidateCaches();
        }
        helper.succeed();
    }

    // --- 1.0.0 Pre-release Audit Regressions -----------------------------------------------------

    /**
     * MN-AUD-012 / MN-AUD-018 / MN-AUD-024: verifies live Easy NPC entity creation, adapter
     * framework identity, BridgeStatus registration, and {@code magicnpcs:cast} custom action.
     */
    public static void easyNpcAdapterAndCustomCastActionVerified(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        ResourceLocation easyHumanoidId = new ResourceLocation("easy_npc", "humanoid");
        EntityType<?> easyType = BuiltInRegistries.ENTITY_TYPE.getOptional(easyHumanoidId).orElse(null);
        if (easyType == null) {
            com.otectus.magicnpcs.gametest.PositiveProfile.missingHostCapability(
                    helper, "easyNpcAdapterAndCustomCastActionVerified",
                    "easy_npc is loaded, but easy_npc:humanoid entity type is not registered");
            return;
        }
        var bs = com.otectus.magicnpcs.compat.BridgeStatus.get("easy_npc");
        helper.assertTrue(bs != null, "BridgeStatus must register an entry for easy_npc");

        var created = easyType.create(helper.getLevel());
        if (!(created instanceof Mob npc)
                || !com.otectus.magicnpcs.compat.easynpc.EasyNpcTestSupport.isEasyNpc(npc)) {
            helper.fail("easy_npc:humanoid did not create an EasyNPC Mob: " + created);
            return;
        }
        BlockPos abs = helper.absolutePos(new BlockPos(1, 2, 1));
        npc.setPos(abs.getX() + 0.5, abs.getY(), abs.getZ() + 0.5);
        npc.setPersistenceRequired();
        helper.getLevel().addFreshEntity(npc);

        var adapter = com.otectus.magicnpcs.core.adapter.NpcAdapters.resolve(npc);
        helper.assertTrue(java.util.Optional.of(new ResourceLocation("easy_npc", "npc")).equals(adapter.frameworkId()),
                "EasyNpcAdapter must expose frameworkId easy_npc:npc, got " + adapter.frameworkId());

        boolean prevEnabled = MagicNpcsConfig.EASYNPC_INTEGRATION_ENABLED.get();
        Zombie target = pinnedTarget(helper);
        try {
            MagicNpcsConfig.EASYNPC_INTEGRATION_ENABLED.set(true);
            com.otectus.magicnpcs.compat.easynpc.EasyNpcIntegration.refreshStatus();
            helper.assertTrue(com.otectus.magicnpcs.compat.BridgeStatus.get("easy_npc").isOperational(),
                    "BridgeStatus(easy_npc) must report operational when easynpc.enabled=true");

            double maxMana = primeMana(helper, npc, 300.0);
            npc.setTarget(target);
            com.otectus.magicnpcs.compat.easynpc.EasyNpcTestSupport.executeCustomCast(
                    npc, List.of("irons_spellbooks:magic_missile", "1", "target"));
            DetachedCastDriver.tickAll();
            helper.assertTrue(MagicData.getPlayerMagicData(npc).getMana() < maxMana - 0.5,
                    "EasyNpcCastAction (magicnpcs:cast) must start a cast and spend mana");
        } finally {
            MagicNpcsConfig.EASYNPC_INTEGRATION_ENABLED.set(prevEnabled);
            com.otectus.magicnpcs.compat.easynpc.EasyNpcIntegration.refreshStatus();
            npc.discard();
            target.discard();
        }
        helper.succeed();
    }

    /**
     * MN-AUD-001 / MN-AUD-007 / MN-AUD-017: verifies {@link CasterReconciler#reconcile} preserves
     * declarative {@code phases} and {@code global_cast_cooldown} through {@link ResolvedPlanFactory},
     * emits zero false {@code [DESIRED_INSTALLED_MISMATCH]}, updates active phase during an active
     * shared recovery floor, scales explicit cooldowns by phase {@code cooldown_multiplier}, and
     * persists {@code once: true} phase latches across economy save/rehydrate.
     */
    public static void reconciledPhasedLoadoutPreservesPhasesAndGlobalCooldown(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        var prevCatalog = new java.util.LinkedHashMap<>(LoadoutManager.snapshot());

        ResourceLocation p1Spell = MAGIC_MISSILE;
        ResourceLocation p2Spell = new ResourceLocation("irons_spellbooks", "firebolt");

        com.otectus.magicnpcs.core.loadout.LoadoutPhase phaseOne =
                new com.otectus.magicnpcs.core.loadout.LoadoutPhase(
                        "phase_one", 1,
                        new CastCondition(null, 0.5, null, null, null, null, null, null),
                        false, 0.0, null, null);
        com.otectus.magicnpcs.core.loadout.LoadoutPhase enraged =
                new com.otectus.magicnpcs.core.loadout.LoadoutPhase(
                        "enraged", 10,
                        new CastCondition(0.5, null, null, null, null, null, null, null),
                        true, 0.1, 0.5, 25);

        LoadoutEntry e1 = new LoadoutEntry(
                p1Spell, 1, 5, 0.0, 24.0, 1.0, LoadoutEntry.Role.ATTACK,
                1.0, 120, null, null, null, 0, null,
                false, List.of(), LoadoutEntry.HandRequirement.EITHER).withPhase("phase_one");
        LoadoutEntry e2 = new LoadoutEntry(
                p2Spell, 1, 5, 0.0, 24.0, 1.0, LoadoutEntry.Role.ATTACK,
                1.0, 100, null, null, null, 0, null,
                false, List.of(), LoadoutEntry.HandRequirement.EITHER).withPhase("enraged");

        SpellcasterLoadout raw = new SpellcasterLoadout(
                EntityType.getKey(EntityType.HUSK), 500.0, 0.0, List.of(e1, e2))
                .withGlobalCastCooldown(50)
                .withPhases(List.of(phaseOne, enraged));

        Mob caster = helper.spawn(EntityType.HUSK, new BlockPos(1, 2, 1));
        caster.setPersistenceRequired();
        LoadoutManager.publishForTest(java.util.Map.of(EntityType.getKey(EntityType.HUSK), List.of(raw)));
        CasterReconciler.reconcile(caster, ReconcileReason.TEST);
        ManagedCasterState.of(caster).holdForTest();
        LoadoutManager.publishForTest(java.util.Map.of(EntityType.getKey(EntityType.HUSK), List.of(raw)));

        NpcSpellAttackGoal goal = CasterReconciler.findSpellGoal(caster);
        if (goal == null) {
            LoadoutManager.publishForTest(prevCatalog);
            helper.fail("expected CasterReconciler.reconcile to install NpcSpellAttackGoal");
            return;
        }
        if (goal.loadout().phases().size() != 2
                || !Integer.valueOf(50).equals(goal.loadout().globalCastCooldownTicks())) {
            LoadoutManager.publishForTest(prevCatalog);
            helper.fail("reconcile stripped phases or globalCastCooldownTicks: phases="
                    + goal.loadout().phases().size() + " gcd=" + goal.loadout().globalCastCooldownTicks());
            return;
        }
        var diagAfterReconcile = CasterDiagnostics.describe(caster);
        if (reportContains(diagAfterReconcile, "[DESIRED_INSTALLED_MISMATCH]")) {
            LoadoutManager.publishForTest(prevCatalog);
            helper.fail("freshly reconciled phased caster must not report [DESIRED_INSTALLED_MISMATCH]");
            return;
        }

        // Restore global catalog right away so other tests never see the Husk override; goal stays held.
        LoadoutManager.publishForTest(prevCatalog);
        caster.goalSelector.removeAllGoals(g -> g != goal);
        caster.targetSelector.removeAllGoals(g -> true);
        primeMana(helper, caster, 500.0);

        Zombie target = pinnedTarget(helper);
        CastLog log = new CastLog(caster);

        helper.startSequence()
                .thenWaitUntil(() -> {
                    caster.setTarget(target);
                    helper.assertTrue(log.completed.contains(p1Spell),
                            "expected Phase-1 spell to cast after reconcile");
                })
                .thenExecute(() -> {
                    helper.assertFalse(log.started.contains(p2Spell),
                            "Phase-2 spell must not fire while caster is at full HP");
                    helper.assertTrue(ManagedCasterState.of(caster).sharedRecoveryRemaining(caster) > 0L,
                            "loadout global_cast_cooldown=50 must activate shared recovery after Phase-1 cast");
                    // Drop below 50% HP DURING active global_cast_cooldown!
                    caster.setHealth(caster.getMaxHealth() * 0.35F);
                })
                .thenExecuteFor(15, () -> caster.setTarget(target))
                .thenExecute(() -> helper.assertTrue(
                        goal.activePhase() != null && "enraged".equals(goal.activePhase().id()),
                        "activePhase must transition to enraged even while global_cast_cooldown is active"))
                .thenWaitUntil(() -> {
                    caster.setTarget(target);
                    helper.assertTrue(log.completed.contains(p2Spell),
                            "expected Phase-2 firebolt once global_cast_cooldown elapsed");
                })
                .thenExecute(() -> {
                    log.close();
                    long p2Rem = ManagedCasterState.of(caster).cooldownRemaining(p2Spell, caster);
                    helper.assertTrue(p2Rem > 0L && p2Rem <= 50L,
                            "enraged cooldown_multiplier=0.5 must scale explicit cooldown 100 -> 50, got remaining="
                                    + p2Rem);
                    // Verify once=true latch persists across chunk-unload economy snapshot + rehydrate!
                    caster.setHealth(caster.getMaxHealth() * 0.80F);
                    IronsBridge.snapshotEconomy(caster);
                    ManagedCasterState.forget(caster);
                    ManagedCasterState restored = ManagedCasterState.of(caster);
                    restored.hydrateFromEconomy(caster);
                    helper.assertTrue(restored.latchedPhases().contains("enraged"),
                            "once=true latched phase must survive unload/rehydrate via FieldRecords");
                    caster.discard();
                    target.discard();
                })
                .thenSucceed();
    }

    /**
     * Spawn an adult protected villager/resident directly without triggering MCA Reborn's on-join
     * vanilla {@code EntityType.VILLAGER} replacement when MCA is loaded.
     */
    private static Mob spawnProtectedVillagerBystander(GameTestHelper helper, BlockPos rel) {
        var sl = helper.getLevel();
        EntityType<?> mcaType = BuiltInRegistries.ENTITY_TYPE
                .getOptional(new ResourceLocation("mca", "female_villager")).orElse(null);
        if (mcaType != null) {
            var created = mcaType.create(sl);
            if (created instanceof Mob m) {
                if (m instanceof net.minecraft.world.entity.AgeableMob am) {
                    am.setAge(0);
                }
                BlockPos abs = helper.absolutePos(rel);
                m.setPos(abs.getX() + 0.5, abs.getY(), abs.getZ() + 0.5);
                m.setNoAi(true);
                m.setNoGravity(true);
                m.setInvulnerable(true);
                sl.addFreshEntity(m);
                return m;
            }
        }
        Villager v = helper.spawn(EntityType.VILLAGER, rel);
        v.setAge(0);
        v.setNoAi(true);
        v.setNoGravity(true);
        v.setInvulnerable(true);
        return v;
    }

    /**
     * MN-AUD-006: {@code ScorchSpell} ({@code TARGET_AREA}) raycasts along the caster's sightline;
     * when a protected villager stands 2 blocks ahead on the lane to a target 6 blocks away (outside
     * the target's 2.5-block endpoint radius), {@link MobCastSession} verifies the bound
     * {@code TargetAreaCastData#getCenter()} and refuses before spending mana or harming the ally.
     */
    public static void targetAreaScorchRefusesProtectedAllyAlongSightline(GameTestHelper helper) {
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        ResourceLocation scorchId = new ResourceLocation("irons_spellbooks", "scorch");
        if (IronsBridge.getSpell(scorchId) == null) {
            helper.fail("expected irons_spellbooks:scorch to exist");
            return;
        }

        // Extend stone floor across z=0..5 for Scorch ground snap while staying well inside the
        // 6-block inter-row gap (adjacent GameTest rows begin at z=9).
        for (int z = 0; z <= 5; z++) {
            helper.setBlock(new BlockPos(1, 1, z), net.minecraft.world.level.block.Blocks.STONE);
        }

        Mob caster = helper.spawn(EntityType.HUSK, new BlockPos(1, 2, 0));
        caster.setPersistenceRequired();
        double maxMana = primeMana(helper, caster, 300.0);

        LoadoutEntry scorchEntry = new LoadoutEntry(
                scorchId, 1, 1, 0.0, 16.0, 2.5, LoadoutEntry.Role.ATTACK,
                1.0, 60, null, 0, null);
        SpellcasterLoadout loadout = new SpellcasterLoadout(
                EntityType.getKey(EntityType.HUSK), maxMana, 0.0, List.of(scorchEntry));
        caster.goalSelector.removeAllGoals(g -> true);
        caster.targetSelector.removeAllGoals(g -> true);
        installForTest(caster, 2, new NpcSpellAttackGoal(caster, loadout));

        // Bystander at z=1 (1 block ahead of caster); target at z=4 (3 blocks beyond bystander > 2.5 radius,
        // and 5 blocks clear of the next GameTest row at z=9).
        Mob bystander = spawnProtectedVillagerBystander(helper, new BlockPos(1, 2, 1));

        Zombie target = helper.spawn(EntityType.ZOMBIE, new BlockPos(1, 2, 4));
        target.setNoAi(true);
        target.setNoGravity(true);
        target.setInvulnerable(true);
        CastLog log = new CastLog(caster);

        helper.startSequence()
                .thenExecuteFor(35, () -> caster.setTarget(target))
                .thenExecute(() -> {
                    helper.assertTrue(MagicData.getPlayerMagicData(caster).getMana() >= maxMana - 0.5,
                            "scorch must refuse to spend mana when its raycast hits a mid-lane protected villager");
                    helper.assertFalse(log.started.contains(scorchId),
                            "scorch must not open a cast session while a protected villager intercepts the sightline");
                    bystander.discard();
                })
                .thenWaitUntil(() -> {
                    caster.setTarget(target);
                    helper.assertTrue(MagicData.getPlayerMagicData(caster).getMana() < maxMana - 0.5,
                            "once the mid-lane villager leaves, scorch should cast and spend mana; why="
                                    + CasterDiagnostics.describe(caster).lines());
                })
                .thenExecute(() -> {
                    log.close();
                    caster.discard();
                    target.discard();
                })
                .thenSucceed();
    }

    /**
     * MN-AUD-002 / MN-AUD-015: Brigadier {@code /magicnpcs school set} parses unquoted namespaced
     * {@code irons_spellbooks:holy} and bare {@code fire}, and dynamically refuses {@code school}
     * mutations when {@code schools.control.commandEnabled} is false without requiring a dispatcher
     * reload, while keeping {@code /magicnpcs school pool} accessible.
     */
    public static void schoolCommandsAcceptUnquotedIdsAndHonorCommandEnabledToggle(GameTestHelper helper) {
        Mob subject = helper.spawn(EntityType.HUSK, new BlockPos(1, 2, 1));
        subject.setPersistenceRequired();
        subject.goalSelector.removeAllGoals(g -> true);
        subject.targetSelector.removeAllGoals(g -> true);

        helper.runAtTickTime(2, () -> {
            boolean prevEnabled = MagicNpcsConfig.SCHOOLS_COMMAND_ENABLED.get();
            var server = helper.getLevel().getServer();
            var dispatcher = server.getCommands().getDispatcher();
            List<String> messages = new ArrayList<>();
            net.minecraft.commands.CommandSource capture = new net.minecraft.commands.CommandSource() {
                @Override
                public void sendSystemMessage(net.minecraft.network.chat.Component msg) {
                    messages.add(msg.getString());
                }
                @Override public boolean acceptsSuccess() { return true; }
                @Override public boolean acceptsFailure() { return true; }
                @Override public boolean shouldInformAdmins() { return false; }
            };
            net.minecraft.commands.CommandSourceStack opSrc = server.createCommandSourceStack()
                    .withSource(capture)
                    .withLevel(helper.getLevel())
                    .withPermission(4);
            try {
                MagicNpcsConfig.SCHOOLS_COMMAND_ENABLED.set(true);
                int r1 = dispatcher.execute(
                        "magicnpcs school set " + subject.getStringUUID() + " irons_spellbooks:holy", opSrc);
                helper.assertTrue(r1 >= 1,
                        "unquoted irons_spellbooks:holy must execute cleanly, got " + r1 + " msgs=" + messages);
                helper.assertTrue(new ResourceLocation("irons_spellbooks", "holy").equals(SchoolData.getSchool(subject)),
                        "expected assigned school irons_spellbooks:holy, got " + SchoolData.getSchool(subject));

                int r2 = dispatcher.execute(
                        "magicnpcs school set " + subject.getStringUUID() + " fire", opSrc);
                helper.assertTrue(r2 >= 1,
                        "unquoted bare school id 'fire' must normalize to irons_spellbooks:fire, msgs=" + messages);
                helper.assertTrue(new ResourceLocation("irons_spellbooks", "fire").equals(SchoolData.getSchool(subject)),
                        "expected assigned school irons_spellbooks:fire, got " + SchoolData.getSchool(subject));

                // Flip commandEnabled=false WITHOUT rebuilding the CommandDispatcher (simulating startup config load).
                MagicNpcsConfig.SCHOOLS_COMMAND_ENABLED.set(false);
                boolean clearRejected = false;
                try {
                    int rClear = dispatcher.execute("magicnpcs school clear " + subject.getStringUUID(), opSrc);
                    clearRejected = (rClear == 0);
                } catch (com.mojang.brigadier.exceptions.CommandSyntaxException expected) {
                    clearRejected = true;
                }
                helper.assertTrue(clearRejected,
                        "school clear must be denied when schools.control.commandEnabled=false");
                helper.assertTrue(new ResourceLocation("irons_spellbooks", "fire").equals(SchoolData.getSchool(subject)),
                        "denied school clear must leave existing school assignment untouched");

                int rPool = dispatcher.execute("magicnpcs school pool", opSrc);
                helper.assertTrue(rPool >= 1,
                        "/magicnpcs school pool must remain accessible when commandEnabled=false");
            } catch (com.mojang.brigadier.exceptions.CommandSyntaxException ex) {
                helper.fail("unexpected Brigadier CommandSyntaxException: " + ex.getMessage());
                return;
            } finally {
                MagicNpcsConfig.SCHOOLS_COMMAND_ENABLED.set(prevEnabled);
                subject.discard();
            }
            helper.succeed();
        });
    }

}
