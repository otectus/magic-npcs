package com.otectus.magicnpcs.core.caster;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Single server-thread reservation coordinator across wind-ups, AI casts, detached scripts, Easy NPC
 * actions, field care, and timed instruction (R04, R07).
 *
 * <p>Guarantees:
 * <ul>
 *   <li>At most ONE active action lease per actor UUID at a time;</li>
 *   <li>At most ONE active recipient claim per {@code (recipientUuid, EffectFamily)} so two healers
 *       cannot both spend wraps or Blessing of Life on the same injured person concurrently (Q14);</li>
 *   <li>Stale leases expire automatically if their owner vanishes without releasing;</li>
 *   <li>Release only frees a lease/claim owned by the exact matching token id.</li>
 * </ul>
 */
public final class ActionLease {

    private static final AtomicLong SEQ = new AtomicLong(1L);

    public enum OwnerKind {
        AI_CAST,
        DETACHED_CAST,
        FIELD_CARE,
        INSTRUCTION_TEACHER,
        INSTRUCTION_PUPIL
    }

    public enum EffectFamily {
        HEAL,
        EXTINGUISH,
        BUFF
    }

    public record Token(long id, UUID actorUuid, OwnerKind kind, long acquiredAt, long expiresAt,
                        UUID claimedRecipient, EffectFamily claimedFamily) {
        public boolean isExpired(long now) {
            return now >= expiresAt;
        }
    }

    private record RecipientKey(UUID recipientUuid, EffectFamily family) {}

    public interface LeaseListener {
        void onLeaseAcquired(Token token);
        void onLeaseReleased(Token token);
    }

    private final Map<UUID, Token> actorLeases = new HashMap<>();
    private final Map<RecipientKey, Long> recipientClaims = new HashMap<>();
    private LeaseListener listener;

    public void setListener(LeaseListener listener) {
        this.listener = listener;
    }

    /**
     * Attempt to acquire an exclusive lease for {@code actorUuid} (and optionally a recipient claim).
     *
     * @param ttlTicks maximum lease lifetime before automatic expiry if abandoned
     * @return the acquired {@link Token}, or {@code null} if the actor or recipient is already reserved
     */
    public Token tryAcquire(UUID actorUuid, OwnerKind kind, long now, long ttlTicks,
                            UUID recipientUuid, EffectFamily family) {
        if (actorUuid == null || kind == null) {
            return null;
        }
        expireStale(now);
        Token existing = actorLeases.get(actorUuid);
        if (existing != null && !existing.isExpired(now)) {
            return null;
        }
        RecipientKey rKey = (recipientUuid != null && family != null)
                ? new RecipientKey(recipientUuid, family) : null;
        if (rKey != null && recipientClaims.containsKey(rKey)) {
            return null;
        }
        long id = SEQ.getAndIncrement();
        long expires = now + Math.max(20L, ttlTicks);
        Token token = new Token(id, actorUuid, kind, now, expires, recipientUuid, family);
        actorLeases.put(actorUuid, token);
        if (rKey != null) {
            recipientClaims.put(rKey, id);
        }
        if (listener != null) {
            listener.onLeaseAcquired(token);
        }
        return token;
    }

    /** Extend an active token's expiry while its channel or timed action is advancing normally. */
    public boolean renew(Token token, long now, long extraTicks) {
        if (token == null) {
            return false;
        }
        Token live = actorLeases.get(token.actorUuid());
        if (live == null || live.id() != token.id()) {
            return false;
        }
        Token refreshed = new Token(live.id(), live.actorUuid(), live.kind(),
                live.acquiredAt(), Math.max(live.expiresAt(), now + Math.max(20L, extraTicks)),
                live.claimedRecipient(), live.claimedFamily());
        actorLeases.put(token.actorUuid(), refreshed);
        return true;
    }

    /** Release only if the stored lease/claim belongs to {@code token}. */
    public void release(Token token) {
        if (token == null) {
            return;
        }
        Token live = actorLeases.get(token.actorUuid());
        boolean removedActor = false;
        if (live != null && live.id() == token.id()) {
            actorLeases.remove(token.actorUuid());
            removedActor = true;
        }
        if (token.claimedRecipient() != null && token.claimedFamily() != null) {
            RecipientKey rKey = new RecipientKey(token.claimedRecipient(), token.claimedFamily());
            Long ownerId = recipientClaims.get(rKey);
            if (Objects.equals(ownerId, token.id())) {
                recipientClaims.remove(rKey);
            }
        }
        if (removedActor && listener != null) {
            listener.onLeaseReleased(live);
        }
    }

    /** Release whatever lease an actor holds unconditionally (e.g. on entity death/unload). */
    public void forceReleaseActor(UUID actorUuid) {
        if (actorUuid == null) {
            return;
        }
        Token removed = actorLeases.remove(actorUuid);
        if (removed != null && removed.claimedRecipient() != null && removed.claimedFamily() != null) {
            RecipientKey rKey = new RecipientKey(removed.claimedRecipient(), removed.claimedFamily());
            if (Objects.equals(recipientClaims.get(rKey), removed.id())) {
                recipientClaims.remove(rKey);
            }
        }
        if (removed != null && listener != null) {
            listener.onLeaseReleased(removed);
        }
    }

    /** @return true if {@code actorUuid} currently has a live non-expired lease. */
    public boolean isBusy(UUID actorUuid, long now) {
        if (actorUuid == null) {
            return false;
        }
        Token t = actorLeases.get(actorUuid);
        if (t == null) {
            return false;
        }
        if (t.isExpired(now)) {
            release(t);
            return false;
        }
        return true;
    }

    /** @return true if {@code actorUuid} is actively executing one of the given owner kinds. */
    public boolean isBusyWith(UUID actorUuid, long now, OwnerKind... kinds) {
        if (actorUuid == null) {
            return false;
        }
        Token t = actorLeases.get(actorUuid);
        if (t == null || t.isExpired(now)) {
            return false;
        }
        for (OwnerKind k : kinds) {
            if (t.kind() == k) {
                return true;
            }
        }
        return false;
    }

    /** @return true if {@code recipientUuid} is currently claimed for {@code family}. */
    public boolean isRecipientClaimed(UUID recipientUuid, EffectFamily family, long now) {
        if (recipientUuid == null || family == null) {
            return false;
        }
        expireStale(now);
        return recipientClaims.containsKey(new RecipientKey(recipientUuid, family));
    }

    /** Expire all abandoned leases whose TTL has passed. Called at server tick start. */
    public void expireStale(long now) {
        if (actorLeases.isEmpty()) {
            return;
        }
        List<Token> expired = listener != null ? new ArrayList<>() : null;
        Iterator<Map.Entry<UUID, Token>> it = actorLeases.entrySet().iterator();
        while (it.hasNext()) {
            Token t = it.next().getValue();
            if (t.isExpired(now)) {
                it.remove();
                if (t.claimedRecipient() != null && t.claimedFamily() != null) {
                    RecipientKey rKey = new RecipientKey(t.claimedRecipient(), t.claimedFamily());
                    if (Objects.equals(recipientClaims.get(rKey), t.id())) {
                        recipientClaims.remove(rKey);
                    }
                }
                if (expired != null) {
                    expired.add(t);
                }
            }
        }
        if (expired != null && listener != null) {
            for (Token t : expired) {
                listener.onLeaseReleased(t);
            }
        }
    }

    public int activeLeaseCount() {
        return actorLeases.size();
    }

    public int activeClaimCount() {
        return recipientClaims.size();
    }

    public void clear() {
        if (listener != null && !actorLeases.isEmpty()) {
            List<Token> snapshot = new ArrayList<>(actorLeases.values());
            actorLeases.clear();
            recipientClaims.clear();
            for (Token t : snapshot) {
                listener.onLeaseReleased(t);
            }
            return;
        }
        actorLeases.clear();
        recipientClaims.clear();
    }
}
