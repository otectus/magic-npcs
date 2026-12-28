package com.otectus.magicnpcs.core.training;

import com.otectus.magicnpcs.api.event.MagicNpcSchoolChangedEvent;
import com.otectus.magicnpcs.config.MagicNpcsConfig;
import com.otectus.magicnpcs.core.SchoolData;
import com.otectus.magicnpcs.core.adapter.NpcAdapters;
import com.otectus.magicnpcs.core.assignment.ActorPolicy;
import com.otectus.magicnpcs.core.assignment.HostPolicyHooks;
import com.otectus.magicnpcs.core.caster.ManagedCasterState;
import com.otectus.magicnpcs.core.persistence.FieldRecords;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Optional MCA: Kingdoms settlement mage commissioning service (1.0.0 Phase D).
 *
 * <p>Allows authorized settlement leaders/military authorities (verified live through
 * {@link HostPolicyHooks.KingdomsHook#queryAuthority}) to commission existing settlement MCA guards
 * or owned Villager Recruits into a configured Iron's magic school for a configurable item cost.
 * Strictly honors:
 * <ul>
 *   <li>Live MCA: Kingdoms authority ({@code MILITARY_SITES}, {@code LOCAL}, or {@code REALM}) and
 *       optional {@code allowedRoles};</li>
 *   <li>Live Recruit ownership and minimum rank (never bypasses another player's ownership or
 *       duplicates recruits);</li>
 *   <li>MCA: Crime custody, MCA: Mob Compatibility proxy/surrender, and authored loadout locks;</li>
 *   <li>Atomic cost verification and consumption (zero cost spent on any refusal).</li>
 * </ul>
 */
public final class KingdomsCommissionService {

    public enum Status {
        SUCCESS,
        DISABLED_OR_UNAVAILABLE,
        NO_SETTLEMENT,
        AUTHORITY_DENIED,
        ROLE_DENIED,
        ACTOR_INELIGIBLE,
        NOT_MILITARY_UNIT,
        OWNERSHIP_DENIED,
        RANK_TOO_LOW,
        SCHOOL_DISALLOWED,
        SCHOOL_UNUSABLE,
        ALREADY_ASSIGNED,
        INSUFFICIENT_COST,
        COMMIT_FAILED
    }

    public record Outcome(
            Status status,
            String messageKey,
            List<String> args,
            String settlementName,
            UUID settlementId
    ) {
        public boolean ok() { return status == Status.SUCCESS; }
    }

    private KingdomsCommissionService() {}

    /** Pure authority-policy check (unit-testable without a Minecraft server). */
    public static Status evaluateAuthority(HostPolicyHooks.KingdomsHook.SettlementAuthority auth,
                                           String requiredAuthority,
                                           List<String> allowedRoles) {
        if (auth == null || !auth.available()) {
            return Status.DISABLED_OR_UNAVAILABLE;
        }
        if (!auth.settlementFound() || auth.settlementId() == null) {
            return Status.NO_SETTLEMENT;
        }
        String mode = requiredAuthority == null ? "MILITARY_SITES" : requiredAuthority.trim().toUpperCase(Locale.ROOT);
        boolean hasAuth = switch (mode) {
            case "LOCAL" -> auth.hasLocalAuthority();
            case "REALM" -> auth.hasRealmAuthority();
            default -> auth.canManageMilitarySites();
        };
        if (!hasAuth) {
            return Status.AUTHORITY_DENIED;
        }
        if (allowedRoles != null && !allowedRoles.isEmpty()) {
            String role = auth.actingRole() == null ? "" : auth.actingRole().trim().toUpperCase(Locale.ROOT);
            boolean matched = false;
            for (String allowed : allowedRoles) {
                if (allowed != null && allowed.trim().equalsIgnoreCase(role)) {
                    matched = true;
                    break;
                }
            }
            if (!matched) {
                return Status.ROLE_DENIED;
            }
        }
        return Status.SUCCESS;
    }

    /** Pure school-allowlist check for commissioning. */
    public static boolean isSchoolAllowed(ResourceLocation schoolId, List<ResourceLocation> allowedSchools) {
        return schoolId != null && allowedSchools != null && allowedSchools.contains(schoolId);
    }

    /** Normalize a bare school path (e.g. {@code fire} parsed as {@code minecraft:fire}) to {@code irons_spellbooks:<path>}. */
    public static ResourceLocation normalizeSchoolId(ResourceLocation raw, List<ResourceLocation> allowedPool) {
        if (raw == null) {
            return null;
        }
        if ("minecraft".equals(raw.getNamespace())
                && (allowedPool == null || !allowedPool.contains(raw))) {
            ResourceLocation irons = ResourceLocation.tryParse("irons_spellbooks:" + raw.getPath());
            if (irons != null) {
                return irons;
            }
        }
        return raw;
    }

    /** Server-authoritative commissioning transaction for one guard/recruit target. */
    public static Outcome commission(ServerPlayer player, ServerLevel level, Mob target, ResourceLocation rawSchoolId) {
        if (player == null || level == null || target == null || rawSchoolId == null
                || !player.isAlive() || player.isSpectator() || ActorPolicy.isFakePlayer(player)) {
            return fail(Status.ACTOR_INELIGIBLE, "message.magicnpcs.refuse.player_state", List.of());
        }
        if (target.level() != player.level() || target.level() != level) {
            return fail(Status.ACTOR_INELIGIBLE, "message.magicnpcs.unavailable", List.of());
        }
        if (!MagicNpcsConfig.integrationKingdomsEnabled()
                || !MagicNpcsConfig.kingdomsMageCommissioningEnabled()
                || !MagicNpcsConfig.spellcastingEnabled()
                || !MagicNpcsConfig.SCHOOLS_ENABLED.get()) {
            return fail(Status.DISABLED_OR_UNAVAILABLE, "message.magicnpcs.commission.disabled", List.of());
        }
        HostPolicyHooks.KingdomsHook kh = HostPolicyHooks.kingdoms().orElse(null);
        HostPolicyHooks.IronsHook ih = HostPolicyHooks.irons().orElse(null);
        if (kh == null || ih == null || !ih.isLoaded()) {
            return fail(Status.DISABLED_OR_UNAVAILABLE, "message.magicnpcs.commission.disabled", List.of());
        }
        List<ResourceLocation> kingdomsSchools = MagicNpcsConfig.kingdomsAllowedMageSchools();
        ResourceLocation schoolId = normalizeSchoolId(rawSchoolId, kingdomsSchools);

        // 1) Eligibility (adult, custody, proxy, surrender, native caster, disabled type).
        ActorPolicy.EligibilityVerdict elig = ActorPolicy.checkEligibility(target, true);
        if (!elig.allowed()) {
            return fail(Status.ACTOR_INELIGIBLE,
                    elig.messageKey() != null ? elig.messageKey() : "message.magicnpcs.refuse.not_eligible",
                    List.of());
        }

        // 2) Target must be a settlement military unit (MCA guard/archer or owned Villager Recruit),
        //    and MUST pass full ActorPolicy authorization (initiator custody, reach/LOS, allow_training,
        //    MCA heart/mood trust or live Recruit ownership, and 40t/1200t edit locks).
        ActorPolicy.SubjectClass cls = ActorPolicy.classify(target);
        if (cls == ActorPolicy.SubjectClass.MCA_RESIDENT) {
            boolean isGuard = HostPolicyHooks.mca().map(h -> h.isOperational() && h.isGuard(target)).orElse(false);
            if (!isGuard) {
                return fail(Status.NOT_MILITARY_UNIT, "message.magicnpcs.commission.not_military", List.of());
            }
            ActorPolicy.AuthorityVerdict guardAuth = ActorPolicy.authorizePlayer(
                    player, target, ActorPolicy.ActionKind.COMMISSION_SCHOOL);
            if (!guardAuth.allowed()) {
                return fail(Status.ACTOR_INELIGIBLE,
                        guardAuth.messageKey() != null ? guardAuth.messageKey() : "message.magicnpcs.teacher.trust",
                        List.of());
            }
        } else if (cls == ActorPolicy.SubjectClass.RECRUIT) {
            // Never bypass live recruit ownership, custody, reach, allow_training, or edit locks!
            ActorPolicy.AuthorityVerdict own = ActorPolicy.authorizePlayer(
                    player, target, ActorPolicy.ActionKind.COMMISSION_SCHOOL);
            if (!own.allowed()) {
                return fail(Status.OWNERSHIP_DENIED,
                        own.messageKey() != null ? own.messageKey() : "message.magicnpcs.owner", List.of());
            }
            int minRank = MagicNpcsConfig.kingdomsMinRecruitRank();
            if (minRank > 0) {
                int rank = Math.max(0, NpcAdapters.resolve(target).level(target));
                if (rank < minRank) {
                    return fail(Status.RANK_TOO_LOW, "message.magicnpcs.commission.rank_too_low",
                            List.of(String.valueOf(minRank)));
                }
            }
        } else {
            return fail(Status.NOT_MILITARY_UNIT, "message.magicnpcs.commission.not_military", List.of());
        }

        // 3) Live MCA: Kingdoms settlement authority + role check (prefers entity home settlement).
        HostPolicyHooks.KingdomsHook.SettlementAuthority auth = kh.queryAuthority(player, level, target);
        Status authStatus = evaluateAuthority(
                auth, MagicNpcsConfig.kingdomsRequiredAuthority(), MagicNpcsConfig.kingdomsAllowedRoles());
        String safeRole = (auth == null || auth.actingRole() == null || auth.actingRole().isBlank())
                ? "NONE" : auth.actingRole();
        if (authStatus != Status.SUCCESS) {
            return switch (authStatus) {
                case DISABLED_OR_UNAVAILABLE ->
                        fail(authStatus, "message.magicnpcs.commission.disabled", List.of());
                case NO_SETTLEMENT ->
                        fail(authStatus, "message.magicnpcs.commission.no_settlement", List.of());
                case ROLE_DENIED ->
                        fail(authStatus, "message.magicnpcs.commission.role_denied", List.of(safeRole));
                default ->
                        fail(Status.AUTHORITY_DENIED, "message.magicnpcs.commission.no_authority",
                                List.of(safeRole));
            };
        }

        // 4) School availability (both kingdoms.allowedMageSchools AND schools.allowedSchools) & usability check.
        if (!isSchoolAllowed(schoolId, kingdomsSchools)
                || !isSchoolAllowed(schoolId, MagicNpcsConfig.allowedSchoolIds())) {
            return fail(Status.SCHOOL_DISALLOWED, "message.magicnpcs.commission.school_disallowed",
                    List.of(schoolId.toString()));
        }
        if (SchoolData.mode(target) == SchoolData.Mode.MANUAL_SCHOOL
                && schoolId.equals(SchoolData.getSchool(target))) {
            return fail(Status.ALREADY_ASSIGNED, "message.magicnpcs.commission.already_assigned",
                    List.of(target.getName().getString(), schoolId.toString()));
        }
        if (!ih.isSchoolUsable(target, schoolId)) {
            return fail(Status.SCHOOL_UNUSABLE, "message.magicnpcs.no_spells", List.of());
        }

        // 5) Cost check (waived in Creative or when costCount == 0).
        int costCount = player.isCreative() ? 0 : MagicNpcsConfig.kingdomsCostCount();
        ResourceLocation costItemId = MagicNpcsConfig.kingdomsCostItem();
        Item costItem = BuiltInRegistries.ITEM.getOptional(costItemId).orElse(null);
        if (costCount > 0) {
            if (costItem == null || countItem(player, costItem) < costCount) {
                String itemName = costItem == null ? costItemId.toString() : costItem.getDescription().getString();
                return fail(Status.INSUFFICIENT_COST, "message.magicnpcs.commission.short_cost",
                        List.of(String.valueOf(costCount), itemName));
            }
        }

        // 6) Re-verify settlement identity immediately before commit, then apply transactionally.
        HostPolicyHooks.KingdomsHook.SettlementAuthority confirm = kh.queryAuthority(player, level, target);
        String confirmRole = (confirm == null || confirm.actingRole() == null || confirm.actingRole().isBlank())
                ? "NONE" : confirm.actingRole();
        if (evaluateAuthority(confirm, MagicNpcsConfig.kingdomsRequiredAuthority(),
                MagicNpcsConfig.kingdomsAllowedRoles()) != Status.SUCCESS
                || !auth.settlementId().equals(confirm.settlementId())) {
            return fail(Status.AUTHORITY_DENIED, "message.magicnpcs.commission.no_authority",
                    List.of(confirmRole));
        }

        boolean applied = ih.applyManualSchool(target, schoolId, MagicNpcSchoolChangedEvent.ChangeSource.COMMAND);
        if (!applied) {
            return fail(Status.COMMIT_FAILED, "message.magicnpcs.no_spells", List.of());
        }
        if (costCount > 0) {
            consumeItem(player, costItem, costCount);
        }
        FieldRecords records = FieldRecords.get(level);
        if (records != null && !records.isReadOnly()) {
            long now = ManagedCasterState.gameTime(target);
            FieldRecords.ActorRecord ar = records.getOrCreateActor(
                    target.getUUID(), ActorPolicy.identityDomain(target), level.getSeed(), now);
            ar.recordEdit(player.getUUID(), now, MagicNpcsConfig.fieldChangeLockTicks(),
                    cls == ActorPolicy.SubjectClass.MCA_RESIDENT);
            records.markModified();
        }
        String rawSettlementName = auth.settlementName() == null ? "" : auth.settlementName();
        String settlementLabel = rawSettlementName.isBlank()
                ? auth.settlementId().toString() : rawSettlementName;
        return new Outcome(Status.SUCCESS, "message.magicnpcs.commission.success",
                List.of(target.getName().getString(), schoolId.toString(), settlementLabel),
                settlementLabel, auth.settlementId());
    }

    private static Outcome fail(Status status, String key, List<String> args) {
        return new Outcome(status, key, args, "", null);
    }

    private static int countItem(ServerPlayer player, Item item) {
        int total = 0;
        var inv = player.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty() && st.is(item)) {
                total += st.getCount();
            }
        }
        return total;
    }

    private static void consumeItem(ServerPlayer player, Item item, int amount) {
        int remaining = amount;
        var inv = player.getInventory();
        for (int i = 0; i < inv.getContainerSize() && remaining > 0; i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty() && st.is(item)) {
                int take = Math.min(remaining, st.getCount());
                st.shrink(take);
                remaining -= take;
            }
        }
        player.inventoryMenu.broadcastChanges();
    }
}
