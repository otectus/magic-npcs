package com.otectus.magicnpcs.core.assignment;

import com.otectus.magicnpcs.config.MagicNpcsConfig;
import com.otectus.magicnpcs.core.adapter.NpcAdapter;
import com.otectus.magicnpcs.core.adapter.NpcAdapters;
import com.otectus.magicnpcs.core.caster.FrameworkEligibility;
import com.otectus.magicnpcs.core.caster.ManagedCasterState;
import com.otectus.magicnpcs.core.loadout.LoadoutManager;
import com.otectus.magicnpcs.core.loadout.LoadoutResolution;
import com.otectus.magicnpcs.core.loadout.SpellcasterLoadout;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.WanderingTrader;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.util.FakePlayer;

import java.util.Optional;
import java.util.UUID;

/**
 * Single authoritative gate for actor eligibility and player interaction authority (R01, A01, A02).
 *
 * <p>Consulted before any read-to-mutate preview, Tome open, school change, lesson instruction,
 * teaching, supply delivery, cast validation, or reconciliation. Produces zero entity NBT writes
 * and consumes zero RNG.
 */
public final class ActorPolicy {

    /** Maximum Euclidean distance from player eye position to nearest point on subject hitbox (§5 R01). */
    public static final double MAX_INTERACT_RANGE = 5.0D;
    public static final double MAX_INTERACT_RANGE_SQR = MAX_INTERACT_RANGE * MAX_INTERACT_RANGE;

    /** Minimum per-subject edit interval across all actors including the previous author (§5 R01). */
    public static final long SUBJECT_EDIT_INTERVAL_TICKS = 40L;

    private ActorPolicy() {}

    /** Category of player interaction being authorized. */
    public enum ActionKind {
        INSPECT,
        LEARN_PRACTICAL,
        LEARN_MAGICAL,
        WATCH,
        TEACH_PRACTICAL,
        TEACH_MAGICAL,
        SUPPLY_WRAPS,
        ASSIGN_SCHOOL,
        COMMISSION_SCHOOL,
        STOP_CASTING,
        RETURN_TO_AUTO,
        REMOVE_LESSON,
        CONVERSATION_HINT
    }

    /** High-level classification of a living subject for authority rules (§5 R01 table). */
    public enum SubjectClass {
        VANILLA_VILLAGER,
        MCA_RESIDENT,
        RECRUIT,
        OWNED_MOB,
        AUTHORED_FRAMEWORK,
        OTHER_MOB
    }

    /** Why an actor is allowed or refused at the hard eligibility layer. */
    public enum EligibilityCode {
        ALLOWED,
        CLIENT_SIDE,
        UNAVAILABLE,
        NATIVE_CASTER,
        PROXY_QUARANTINED,
        CUSTODY_OR_RESTRAINED,
        FRAMEWORK_REFUSED,
        TYPE_DISABLED,
        NAMESPACE_DISABLED,
        MCA_QUARANTINED,
        NOT_ADULT,
        SPECIAL_PROFESSION_EXCLUDED
    }

    /** Result of hard actor eligibility (independent of which player is asking). */
    public record EligibilityVerdict(EligibilityCode code, String messageKey, String detail) {
        public static final EligibilityVerdict OK = new EligibilityVerdict(EligibilityCode.ALLOWED, null, null);

        public boolean allowed() {
            return code == EligibilityCode.ALLOWED;
        }

        public static EligibilityVerdict deny(EligibilityCode code, String messageKey, String detail) {
            return new EligibilityVerdict(code, messageKey, detail);
        }
    }

    /** Result of authorizing a specific player to perform an {@link ActionKind} on a subject. */
    public record AuthorityVerdict(boolean allowed, String messageKey, String detail, UUID settlementId) {
        public static final AuthorityVerdict OK = new AuthorityVerdict(true, null, null, null);

        public static AuthorityVerdict allow(UUID settlementId) {
            return new AuthorityVerdict(true, null, null, settlementId);
        }

        public static AuthorityVerdict deny(String messageKey, String detail) {
            return new AuthorityVerdict(false, messageKey, detail, null);
        }
    }

    // --- Pure decision helpers (unit-testable without Minecraft server) --------------------------

    /**
     * Pure hard-eligibility gate (Q03 / A01). Separates hard exclusions from whether any loadout
     * JSON exists for the entity type.
     */
    public static EligibilityVerdict decideHardEligibility(ResourceLocation entityType,
                                                           boolean isMcaNamespace,
                                                           boolean typeDisabled,
                                                           boolean compatEnabled,
                                                           boolean mcaOperational,
                                                           boolean mcaQuarantined,
                                                           boolean isProxy,
                                                           boolean inCustody,
                                                           FrameworkEligibility.Verdict framework) {
        if (isProxy) {
            return EligibilityVerdict.deny(EligibilityCode.PROXY_QUARANTINED,
                    "message.magicnpcs.refuse.proxy", "proxied social entity");
        }
        if (inCustody) {
            return EligibilityVerdict.deny(EligibilityCode.CUSTODY_OR_RESTRAINED,
                    "message.magicnpcs.refuse.custody", "subject is in custody or restrained");
        }
        if (framework != null && !framework.allowed()) {
            return EligibilityVerdict.deny(EligibilityCode.FRAMEWORK_REFUSED,
                    "message.magicnpcs.refuse.framework", framework.detail());
        }
        if (typeDisabled) {
            return EligibilityVerdict.deny(EligibilityCode.TYPE_DISABLED,
                    "message.magicnpcs.refuse.type_disabled",
                    entityType + " is listed in general.disabledEntityTypes");
        }
        if (isMcaNamespace) {
            if (!compatEnabled) {
                return EligibilityVerdict.deny(EligibilityCode.NAMESPACE_DISABLED,
                        "message.magicnpcs.refuse.mca_disabled",
                        "compat.mca is false in config/magicnpcs-common.toml");
            }
            if (mcaQuarantined || !mcaOperational) {
                return EligibilityVerdict.deny(EligibilityCode.MCA_QUARANTINED,
                        "message.magicnpcs.refuse.mca_unavailable",
                        "MCA Reborn identity/safety binding is unavailable");
            }
        } else if (!compatEnabled) {
            return EligibilityVerdict.deny(EligibilityCode.NAMESPACE_DISABLED,
                    "message.magicnpcs.refuse.compat_disabled",
                    "compat toggle is disabled for " + (entityType == null ? "unknown" : entityType.getNamespace()));
        }
        return EligibilityVerdict.OK;
    }

    /**
     * Exact distance squared from a point to the nearest point on an axis-aligned bounding box (§5 R01).
     */
    public static double distanceSqrPointToAabb(Vec3 point, AABB box) {
        double dx = Math.max(0.0D, Math.max(box.minX - point.x, point.x - box.maxX));
        double dy = Math.max(0.0D, Math.max(box.minY - point.y, point.y - box.maxY));
        double dz = Math.max(0.0D, Math.max(box.minZ - point.z, point.z - box.maxZ));
        return dx * dx + dy * dy + dz * dz;
    }

    /**
     * Pure MCA trust check matching §8 R11 exact thresholds.
     *
     * @param hearts            existing hearts for player (missing = 0)
     * @param friendThreshold   F >= 1
     * @param immediateFamily   married or parent/child with live non-deceased node
     * @param isGuard           guard/archer role (requires F even for family on edits)
     * @param mood              current mood value
     * @param minTeachingMood   configured minimum mood (default -10)
     * @param action            requested action
     */
    public static AuthorityVerdict decideMcaTrust(int hearts, int friendThreshold,
                                                  boolean immediateFamily, boolean isGuard,
                                                  int mood, int minTeachingMood, ActionKind action) {
        int f = Math.max(1, friendThreshold);
        int magicLearnThreshold = (f + 1) / 2; // ceil(F / 2)
        if (action == ActionKind.INSPECT || action == ActionKind.CONVERSATION_HINT) {
            return AuthorityVerdict.OK;
        }
        if (hearts < 0) {
            return AuthorityVerdict.deny("message.magicnpcs.teacher.trust",
                    "negative hearts refuse non-operator interactions");
        }
        boolean isTeachingOrLearning = action == ActionKind.LEARN_PRACTICAL
                || action == ActionKind.LEARN_MAGICAL
                || action == ActionKind.TEACH_PRACTICAL
                || action == ActionKind.TEACH_MAGICAL;
        if (isTeachingOrLearning && mood < minTeachingMood) {
            return AuthorityVerdict.deny("message.magicnpcs.teacher.low_mood",
                    "mood " + mood + " below minTeachingMood " + minTeachingMood);
        }
        return switch (action) {
            case LEARN_PRACTICAL -> AuthorityVerdict.OK; // nonnegative hearts
            case LEARN_MAGICAL, WATCH -> (hearts >= magicLearnThreshold || immediateFamily)
                    ? AuthorityVerdict.OK
                    : AuthorityVerdict.deny("message.magicnpcs.teacher.trust",
                            "requires >= ceil(F/2) hearts or immediate family");
            case TEACH_PRACTICAL, TEACH_MAGICAL, SUPPLY_WRAPS, ASSIGN_SCHOOL, COMMISSION_SCHOOL,
                    STOP_CASTING, RETURN_TO_AUTO, REMOVE_LESSON -> {
                if (isGuard) {
                    // §8 R11: stopping or changing guard magic/training requires F even for family.
                    yield hearts >= f
                            ? AuthorityVerdict.OK
                            : AuthorityVerdict.deny("message.magicnpcs.teacher.trust",
                                    "guard edits require full friend threshold F");
                }
                yield (hearts >= f || immediateFamily)
                        ? AuthorityVerdict.OK
                        : AuthorityVerdict.deny("message.magicnpcs.teacher.trust",
                                "requires friend threshold F or immediate family");
            }
            default -> AuthorityVerdict.OK;
        };
    }

    /**
     * Pure training-lock and per-subject edit interval check (§5 R01).
     */
    public static AuthorityVerdict decideEditLock(UUID actorId, long now, UUID lockOwner,
                                                  long lockUntil, long lastEditAt, boolean isOperator) {
        if (now - lastEditAt < SUBJECT_EDIT_INTERVAL_TICKS && lastEditAt > 0L) {
            return AuthorityVerdict.deny("message.magicnpcs.refuse.edit_cooldown",
                    "subject was edited less than 40 ticks ago");
        }
        if (lockOwner != null && now < lockUntil && !lockOwner.equals(actorId) && !isOperator) {
            return AuthorityVerdict.deny("message.magicnpcs.refuse.locked",
                    "subject is under another player's training lock");
        }
        return AuthorityVerdict.OK;
    }

    // --- Live entity evaluation ------------------------------------------------------------------

    /** Classify a mob into its authoritative subject category. */
    public static SubjectClass classify(Mob mob) {
        if (mob == null) {
            return SubjectClass.OTHER_MOB;
        }
        ResourceLocation type = EntityType.getKey(mob.getType());
        String ns = type == null ? "" : type.getNamespace();
        if (HostPolicyHooks.mca().map(h -> h.isZombieVillagerEntity(mob)).orElse(false)
                || ("mca".equals(ns) && type != null && type.getPath().contains("zombie"))) {
            return SubjectClass.OTHER_MOB;
        }
        if ("mca".equals(ns) || HostPolicyHooks.mca().map(h -> h.isVillagerEntity(mob)).orElse(false)) {
            return SubjectClass.MCA_RESIDENT;
        }
        if ("recruits".equals(ns)) {
            return SubjectClass.RECRUIT;
        }
        if ("easy_npc".equals(ns) || "customnpcs".equals(ns)) {
            return SubjectClass.AUTHORED_FRAMEWORK;
        }
        if (mob.getClass() == Villager.class) {
            // Exact vanilla Villager class only (no wandering traders or arbitrary modded subclasses by default).
            return SubjectClass.VANILLA_VILLAGER;
        }
        if (mob instanceof OwnableEntity || mob instanceof TamableAnimal) {
            return SubjectClass.OWNED_MOB;
        }
        return SubjectClass.OTHER_MOB;
    }

    /**
     * Evaluate hard actor eligibility for reconciliation, casting, and training (R01 / A01).
     * Never writes NBT and never consumes RNG.
     */
    public static EligibilityVerdict checkEligibility(Mob mob, boolean forSpellcasting) {
        if (mob == null || mob.level().isClientSide()) {
            return EligibilityVerdict.deny(EligibilityCode.CLIENT_SIDE, "message.magicnpcs.unavailable", "client side");
        }
        if (!mob.isAlive() || mob.isRemoved() || mob.isDeadOrDying() || mob.isNoAi()) {
            return EligibilityVerdict.deny(EligibilityCode.UNAVAILABLE, "message.magicnpcs.unavailable", "mob unavailable");
        }
        if (forSpellcasting && HostPolicyHooks.irons().map(h -> h.isNativeMagicEntity(mob)).orElse(false)) {
            return EligibilityVerdict.deny(EligibilityCode.NATIVE_CASTER,
                    "message.magicnpcs.refuse.native_caster", "native Iron's IMagicEntity");
        }

        // Mob Compatibility proxy & quarantine checks.
        Optional<HostPolicyHooks.MobCompatHook> mobCompat = HostPolicyHooks.mobCompat();
        boolean isProxy = false;
        if (mobCompat.isPresent()) {
            if (mobCompat.get().isProxy(mob)) {
                isProxy = true;
            } else if (mobCompat.get().isQuarantined()) {
                ResourceLocation type = EntityType.getKey(mob.getType());
                if (type != null && "mca".equals(type.getNamespace())) {
                    return EligibilityVerdict.deny(EligibilityCode.PROXY_QUARANTINED,
                            "message.magicnpcs.refuse.dependency_unsafe",
                            "Mob Compatibility is installed but unreadable; MCA actors are quarantined");
                }
            }
        }

        // Crime custody/restraint & quarantine checks.
        boolean inCustody = false;
        Optional<HostPolicyHooks.CrimeHook> crime = HostPolicyHooks.crime();
        MinecraftServer server = mob.getServer();
        if (crime.isPresent() && server != null) {
            if (crime.get().isQuarantined()) {
                SubjectClass cls = classify(mob);
                if (cls == SubjectClass.MCA_RESIDENT || cls == SubjectClass.VANILLA_VILLAGER || cls == SubjectClass.RECRUIT) {
                    return EligibilityVerdict.deny(EligibilityCode.CUSTODY_OR_RESTRAINED,
                            "message.magicnpcs.refuse.dependency_unsafe",
                            "Crime is installed but unreadable; governed NPCs are suspended");
                }
            } else if (crime.get().isInCustodyOrRestrained(server, mob.getUUID())) {
                inCustody = true;
            }
        }

        ResourceLocation type = EntityType.getKey(mob.getType());
        boolean isMcaNs = type != null && "mca".equals(type.getNamespace());
        boolean typeDisabled = type != null && MagicNpcsConfig.isEntityTypeDisabled(type);
        boolean compatEnabled = isActorIntegrationEnabled(type);

        boolean mcaOperational = HostPolicyHooks.mca().map(HostPolicyHooks.McaHook::isOperational).orElse(false);
        boolean mcaQuarantined = HostPolicyHooks.mca().map(HostPolicyHooks.McaHook::isQuarantined).orElse(false);

        EligibilityVerdict hard = decideHardEligibility(
                type, isMcaNs, typeDisabled, compatEnabled,
                mcaOperational, mcaQuarantined, isProxy, inCustody,
                FrameworkEligibility.check(mob));
        if (!hard.allowed()) {
            return hard;
        }

        // Adult-only & special-profession checks for MCA and vanilla villagers.
        if (isMcaNs) {
            HostPolicyHooks.McaHook mca = HostPolicyHooks.mca().orElse(null);
            if (mca == null || !mca.isVerifiedAdultResident(mob)) {
                return EligibilityVerdict.deny(EligibilityCode.NOT_ADULT,
                        "message.magicnpcs.refuse.not_adult", "only adult MCA residents may participate");
            }
            if (mca.isExcludedSpecialProfession(mob)) {
                return EligibilityVerdict.deny(EligibilityCode.SPECIAL_PROFESSION_EXCLUDED,
                        "message.magicnpcs.refuse.special_profession", "special MCA profession is read-only");
            }
        } else if (mob instanceof Villager v && v.isBaby()) {
            return EligibilityVerdict.deny(EligibilityCode.NOT_ADULT,
                    "message.magicnpcs.refuse.not_adult", "baby villagers are protected");
        }
        return EligibilityVerdict.OK;
    }

    /**
     * Actor-level integration gate: first-class authored frameworks ({@code easy_npc}, {@code customnpcs})
     * are governed by their dedicated integration switches ({@code integrations.easyNpcEnabled} and
     * {@code customnpcs.bridgeEnabled}, while {@code compat.easynpc} / {@code compat.customnpcs} gate
     * datapack loadouts in {@code LoadoutManager}). Other compat-managed namespaces use {@code compat.<ns>}.
     */
    private static boolean isActorIntegrationEnabled(ResourceLocation type) {
        if (type == null) {
            return true;
        }
        String ns = type.getNamespace();
        if ("easy_npc".equals(ns)) {
            return !MagicNpcsConfig.SPEC.isLoaded() || MagicNpcsConfig.EASYNPC_INTEGRATION_ENABLED.get();
        }
        if ("customnpcs".equals(ns)) {
            return MagicNpcsConfig.customNpcsBridgeEnabled();
        }
        return MagicNpcsConfig.isLoadoutEnabledFor(type);
    }

    /** True if {@code player} is a Forge {@link FakePlayer} (automation denied for training/credit). */
    public static boolean isFakePlayer(net.minecraft.world.entity.player.Player player) {
        return player instanceof FakePlayer;
    }

    /** Stable actor identity domain string stored on {@link com.otectus.magicnpcs.core.persistence.FieldRecords.ActorRecord}. */
    public static String identityDomain(Mob mob) {
        if (mob == null) {
            return "unknown";
        }
        ResourceLocation type = EntityType.getKey(mob.getType());
        return classify(mob).name().toLowerCase(java.util.Locale.ROOT) + ":" + (type == null ? "unknown" : type);
    }

    /** Convenience overload automatically reading lock metadata from {@code FieldRecords}. */
    public static AuthorityVerdict authorizePlayer(ServerPlayer player, Mob subject, ActionKind action) {
        UUID lockOwner = null;
        long lockUntil = 0L;
        long lastEditAt = 0L;
        if (subject != null && subject.level() instanceof ServerLevel sl) {
            com.otectus.magicnpcs.core.persistence.FieldRecords records =
                    com.otectus.magicnpcs.core.persistence.FieldRecords.get(sl);
            if (records != null) {
                com.otectus.magicnpcs.core.persistence.FieldRecords.ActorRecord ar =
                        records.peekActor(subject.getUUID());
                if (ar != null) {
                    lockOwner = ar.changeLockOwner();
                    lockUntil = ar.changeLockUntil();
                    lastEditAt = ar.lastEditAt();
                }
            }
        }
        return authorizePlayer(player, subject, action, action == ActionKind.CONVERSATION_HINT,
                lockOwner, lockUntil, lastEditAt);
    }

    /**
     * Authorize a player to perform {@code action} against {@code subject} (§5 R01).
     * Never writes NBT and never consumes RNG or items.
     */
    public static AuthorityVerdict authorizePlayer(ServerPlayer player, Mob subject, ActionKind action,
                                                   boolean allowConversationMenu,
                                                   UUID lockOwner, long lockUntil, long lastEditAt) {
        if (player == null || subject == null || player.level().isClientSide()) {
            return AuthorityVerdict.deny("message.magicnpcs.unavailable", "not server side");
        }
        if (player instanceof FakePlayer) {
            return AuthorityVerdict.deny("message.magicnpcs.refuse.fake_player", "fake players are denied");
        }
        if (!player.isAlive() || player.isRemoved() || player.isSpectator()) {
            return AuthorityVerdict.deny("message.magicnpcs.refuse.player_state", "player must be alive and non-spectating");
        }
        if (!subject.isAlive() || subject.isRemoved() || subject.level() != player.level()) {
            return AuthorityVerdict.deny("message.magicnpcs.unavailable", "subject unavailable or in another dimension");
        }
        if (!allowConversationMenu && player.containerMenu != player.inventoryMenu) {
            return AuthorityVerdict.deny("message.magicnpcs.refuse.foreign_menu", "another menu is already open");
        }
        // Initiator custody check (Crime §9 R14: check initiator as well).
        MinecraftServer server = player.getServer();
        Optional<HostPolicyHooks.CrimeHook> crime = HostPolicyHooks.crime();
        if (crime.isPresent() && server != null) {
            if (!crime.get().isQuarantined() && crime.get().isInCustodyOrRestrained(server, player.getUUID())) {
                return AuthorityVerdict.deny("message.magicnpcs.refuse.custody", "player is in custody or restrained");
            }
        }

        // Distance (<= 5 blocks eye to nearest hitbox point) and unobstructed sight.
        if (action != ActionKind.CONVERSATION_HINT) {
            if (distanceSqrPointToAabb(player.getEyePosition(), subject.getBoundingBox()) > MAX_INTERACT_RANGE_SQR) {
                return AuthorityVerdict.deny("message.magicnpcs.moved", "subject is out of reach (> 5 blocks)");
            }
            if (!player.hasLineOfSight(subject)) {
                return AuthorityVerdict.deny("message.magicnpcs.refuse.no_sight", "no unobstructed line of sight");
            }
        }

        // Read-only inspect still reports specific refusal reasons gracefully for disabled MCA if identity exists.
        EligibilityVerdict elig = checkEligibility(subject, false);
        if (!elig.allowed()) {
            if (action == ActionKind.INSPECT && (elig.code() == EligibilityCode.NAMESPACE_DISABLED
                    || elig.code() == EligibilityCode.SPECIAL_PROFESSION_EXCLUDED
                    || elig.code() == EligibilityCode.TYPE_DISABLED
                    || elig.code() == EligibilityCode.MCA_QUARANTINED)) {
                // Allow read-only inspection to open and display the exact refusal reason (§5 R06).
                return AuthorityVerdict.OK;
            }
            return AuthorityVerdict.deny(elig.messageKey(), elig.detail());
        }

        boolean isOp = player.hasPermissions(MagicNpcsConfig.schoolCommandPermissionLevel());
        boolean isMutation = isMutatingAction(action);

        // Explicit external datapack winner protection (§5 R01): non-ops cannot edit unless allow_training: true.
        if (isMutation && !isOp && action != ActionKind.SUPPLY_WRAPS) {
            LoadoutResolution peek = LoadoutManager.peek(subject);
            SpellcasterLoadout winner = peek.loadout();
            if (winner != null && !winner.allowTraining()) {
                return AuthorityVerdict.deny("message.magicnpcs.refuse.authored",
                        "explicit loadout " + winner.source() + " does not set allow_training: true");
            }
        }

        SubjectClass subjectClass = classify(subject);
        return switch (subjectClass) {
            case VANILLA_VILLAGER -> authorizeVanillaVillager(player, subject, action, isOp, lockOwner, lockUntil, lastEditAt);
            case MCA_RESIDENT -> authorizeMcaResident(player, subject, action, isOp, lockOwner, lockUntil, lastEditAt);
            case RECRUIT -> authorizeRecruit(player, subject, action, isOp, lastEditAt);
            case OWNED_MOB -> authorizeOwnedMob(player, subject, action, isOp, lastEditAt);
            case AUTHORED_FRAMEWORK -> authorizeAuthored(player, subject, action, isOp);
            case OTHER_MOB -> authorizeOther(player, subject, action, isOp);
        };
    }

    private static AuthorityVerdict authorizeVanillaVillager(ServerPlayer player, Mob subject, ActionKind action,
                                                             boolean isOp, UUID lockOwner, long lockUntil, long lastEditAt) {
        if (subject instanceof WanderingTrader || subject.isBaby()) {
            return AuthorityVerdict.deny("message.magicnpcs.refuse.not_eligible", "wandering traders and babies are not eligible");
        }
        if (action == ActionKind.INSPECT || action == ActionKind.LEARN_PRACTICAL
                || action == ActionKind.LEARN_MAGICAL || action == ActionKind.WATCH) {
            return AuthorityVerdict.OK;
        }
        if (action == ActionKind.SUPPLY_WRAPS) {
            return AuthorityVerdict.OK;
        }
        if (isMutatingAction(action)) {
            return decideEditLock(player.getUUID(), ManagedCasterState.gameTime(subject),
                    lockOwner, lockUntil, lastEditAt, isOp);
        }
        return AuthorityVerdict.OK;
    }

    private static AuthorityVerdict authorizeMcaResident(ServerPlayer player, Mob subject, ActionKind action,
                                                         boolean isOp, UUID lockOwner, long lockUntil, long lastEditAt) {
        HostPolicyHooks.McaHook mca = HostPolicyHooks.mca().orElse(null);
        if (mca == null || !mca.isOperational()) {
            return AuthorityVerdict.deny("message.magicnpcs.refuse.mca_unavailable", "MCA bridge unavailable");
        }
        if (action == ActionKind.CONVERSATION_HINT) {
            return mca.isInteractingWith(subject, player.getUUID())
                    ? AuthorityVerdict.OK
                    : AuthorityVerdict.deny("message.magicnpcs.teacher.busy", "resident is not interacting with you");
        }
        if (action == ActionKind.INSPECT) {
            return AuthorityVerdict.OK;
        }
        // Duty check for training/supply/mutation.
        String dutyBlock = mca.dutyBlocker(subject, true, false);
        if (dutyBlock != null && action != ActionKind.WATCH) {
            return AuthorityVerdict.deny("message.magicnpcs.teacher.busy", dutyBlock);
        }
        if ((action == ActionKind.LEARN_PRACTICAL || action == ActionKind.LEARN_MAGICAL) && !MagicNpcsConfig.mcaMentors()) {
            return AuthorityVerdict.deny("message.magicnpcs.refuse.disabled", "mca.mentors is disabled");
        }

        boolean isGuard = mca.isGuard(subject);
        ServerLevel sl = (ServerLevel) subject.level();
        int hearts = mca.readHeartsReadOnly(subject, player.getUUID());
        boolean family = mca.isImmediateFamily(sl, subject, player.getUUID());
        AuthorityVerdict trust = decideMcaTrust(hearts, mca.friendThreshold(), family, isGuard,
                mca.moodValue(subject), MagicNpcsConfig.mcaMinTeachingMood(), action);
        if (!trust.allowed()) {
            return trust;
        }

        // Kingdoms military-site authority check for guard edits in governed settlements (§9 R14).
        // COMMISSION_SCHOOL evaluates configurable Kingdoms authority modes in KingdomsCommissionService.
        UUID settlementId = null;
        if (isGuard && isMutatingAction(action)
                && action != ActionKind.SUPPLY_WRAPS && action != ActionKind.COMMISSION_SCHOOL) {
            Optional<HostPolicyHooks.KingdomsHook> kingdoms = HostPolicyHooks.kingdoms();
            if (kingdoms.isPresent()) {
                HostPolicyHooks.KingdomsHook.GuardAuthority auth =
                        kingdoms.get().checkGuardEditAuthority(player, sl, subject);
                if (auth.blocked()) {
                    return AuthorityVerdict.deny(auth.reasonKey(), "Kingdoms settlement authority required");
                }
                settlementId = auth.settlementId();
            }
        }

        if (isMutatingAction(action) && action != ActionKind.SUPPLY_WRAPS) {
            AuthorityVerdict lock = decideEditLock(player.getUUID(), ManagedCasterState.gameTime(subject),
                    lockOwner, lockUntil, lastEditAt, isOp);
            if (!lock.allowed()) {
                return lock;
            }
        }
        return AuthorityVerdict.allow(settlementId);
    }

    private static AuthorityVerdict authorizeRecruit(ServerPlayer player, Mob subject, ActionKind action,
                                                     boolean isOp, long lastEditAt) {
        if (action == ActionKind.INSPECT) {
            return AuthorityVerdict.OK;
        }
        if (!MagicNpcsConfig.RECRUITS_INTEGRATION_ENABLED.get()) {
            return AuthorityVerdict.deny("message.magicnpcs.refuse.disabled", "recruits.enabled is false");
        }
        // §5 R01: Resolve live AbstractRecruitEntity.getOwner() and compare UUID. Absent/offline/different owner refuses!
        NpcAdapter adapter = NpcAdapters.resolve(subject);
        Optional<UUID> owner = adapter.ownerId(subject);
        if (owner.isEmpty() || !owner.get().equals(player.getUUID())) {
            return AuthorityVerdict.deny("message.magicnpcs.owner", "only this recruit's live commander may manage it");
        }
        if (isMutatingAction(action) && action != ActionKind.SUPPLY_WRAPS) {
            AuthorityVerdict interval = decideEditLock(player.getUUID(), ManagedCasterState.gameTime(subject),
                    null, 0L, lastEditAt, isOp);
            if (!interval.allowed()) {
                return interval;
            }
        }
        return AuthorityVerdict.OK;
    }

    private static AuthorityVerdict authorizeOwnedMob(ServerPlayer player, Mob subject, ActionKind action,
                                                      boolean isOp, long lastEditAt) {
        if (action == ActionKind.INSPECT) {
            return AuthorityVerdict.OK;
        }
        // §5 R01: Owner may manage existing schools if supported. No lessons for pets in 0.9.2.
        if (action == ActionKind.TEACH_PRACTICAL || action == ActionKind.TEACH_MAGICAL
                || action == ActionKind.SUPPLY_WRAPS || action == ActionKind.LEARN_PRACTICAL
                || action == ActionKind.LEARN_MAGICAL) {
            return AuthorityVerdict.deny("message.magicnpcs.refuse.pets_no_lessons", "pets do not take field lessons in 0.9.2");
        }
        UUID ownerId = null;
        if (subject instanceof OwnableEntity ownable) {
            ownerId = ownable.getOwnerUUID();
        }
        if (ownerId == null || !ownerId.equals(player.getUUID())) {
            return AuthorityVerdict.deny("message.magicnpcs.refuse.not_owner", "only the owner may manage this mob");
        }
        if (subject instanceof TamableAnimal pet && pet.isOrderedToSit() && !MagicNpcsConfig.sittingPetsMayCast()) {
            return AuthorityVerdict.deny("message.magicnpcs.refuse.host_veto", "sitting pet cannot be modified");
        }
        return decideEditLock(player.getUUID(), ManagedCasterState.gameTime(subject), null, 0L, lastEditAt, isOp);
    }

    private static AuthorityVerdict authorizeAuthored(ServerPlayer player, Mob subject, ActionKind action, boolean isOp) {
        if (action == ActionKind.INSPECT) {
            return AuthorityVerdict.OK;
        }
        if (action == ActionKind.LEARN_PRACTICAL || action == ActionKind.LEARN_MAGICAL || action == ActionKind.WATCH) {
            return AuthorityVerdict.deny("message.magicnpcs.refuse.not_teacher", "authored framework NPCs do not teach via Tome");
        }
        // §5 R01: Command or authorized author API only (ops with command permission level).
        if (!isOp) {
            return AuthorityVerdict.deny("message.magicnpcs.refuse.authored", "authored NPCs require operator command or author API");
        }
        return AuthorityVerdict.OK;
    }

    private static AuthorityVerdict authorizeOther(ServerPlayer player, Mob subject, ActionKind action, boolean isOp) {
        if (subject instanceof Enemy) {
            return action == ActionKind.INSPECT
                    ? AuthorityVerdict.OK
                    : AuthorityVerdict.deny("message.magicnpcs.refuse.hostile", "cannot train or learn from hostile mobs");
        }
        if (action == ActionKind.INSPECT) {
            return AuthorityVerdict.OK;
        }
        if (!isOp) {
            return AuthorityVerdict.deny("message.magicnpcs.refuse.not_eligible", "this mob is not an eligible helper or teacher");
        }
        return AuthorityVerdict.OK;
    }

    public static boolean isMutatingAction(ActionKind action) {
        return switch (action) {
            case TEACH_PRACTICAL, TEACH_MAGICAL, SUPPLY_WRAPS, ASSIGN_SCHOOL, COMMISSION_SCHOOL,
                    STOP_CASTING, RETURN_TO_AUTO, REMOVE_LESSON -> true;
            default -> false;
        };
    }

    /** True if the action acquires the shared public-helper 1,200-tick training lock (§5 R01). */
    public static boolean acquiresTrainingLock(ActionKind action) {
        return switch (action) {
            case TEACH_PRACTICAL, TEACH_MAGICAL, ASSIGN_SCHOOL, COMMISSION_SCHOOL,
                    STOP_CASTING, RETURN_TO_AUTO, REMOVE_LESSON -> true;
            default -> false;
        };
    }
}
