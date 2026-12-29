package org.tbk.nostr.relay.plugin;

import lombok.AccessLevel;
import lombok.EqualsAndHashCode;
import lombok.RequiredArgsConstructor;
import lombok.ToString;

import javax.annotation.Nullable;
import java.util.Optional;

import static java.util.Objects.requireNonNull;

/**
 * The answer of a policy. The machine-readable prefix is added to the message of a refusal.
 */
@Experimental
@EqualsAndHashCode
@ToString
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class Decision {

    /**
     * Why something is refused. Reasons may be added: do not switch over them exhaustively.
     */
    @Experimental
    public enum Reason {
        NOT_ALLOWED,
        BLOCKED,
        RATE_LIMITED,
        AUTH_REQUIRED
    }

    private static final Decision ACCEPTED = new Decision(null, "");

    @Nullable
    private final Reason reason;

    private final String message;

    public static Decision accept() {
        return ACCEPTED;
    }

    /**
     * Refuses what is not on a list, but may ask to be: commands, e.g. to join, are handled nevertheless.
     */
    public static Decision notAllowed(String message) {
        return refuse(Reason.NOT_ALLOWED, "blocked", message);
    }

    /**
     * Refuses who is banned, or content that is not accepted.
     */
    public static Decision blocked(String message) {
        return refuse(Reason.BLOCKED, "blocked", message);
    }

    /**
     * Refuses what is too much.
     */
    public static Decision rateLimited(String message) {
        return refuse(Reason.RATE_LIMITED, "rate-limited", message);
    }

    /**
     * Asks the client to log in (NIP-42) and to try again.
     */
    public static Decision authRequired(String message) {
        return refuse(Reason.AUTH_REQUIRED, "auth-required", message);
    }

    private static Decision refuse(Reason reason, String prefix, String message) {
        return new Decision(reason, prefix + ": " + requireNonNull(message));
    }

    public boolean isAccepted() {
        return reason == null;
    }

    /**
     * Returns why it is refused, or empty if accepted.
     */
    public Optional<Reason> reason() {
        return Optional.ofNullable(reason);
    }

    /**
     * Returns the message including its prefix, or an empty string if accepted.
     */
    public String message() {
        return message;
    }
}
