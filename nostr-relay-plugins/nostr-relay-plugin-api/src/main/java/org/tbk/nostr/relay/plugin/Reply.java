package org.tbk.nostr.relay.plugin;

import lombok.AccessLevel;
import lombok.EqualsAndHashCode;
import lombok.RequiredArgsConstructor;
import lombok.ToString;

import static java.util.Objects.requireNonNull;

/**
 * The answer to a command. Messages are sent as they are, i.e. they must include a machine-readable prefix if needed.
 */
@Experimental
@EqualsAndHashCode
@ToString
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class Reply {

    private final boolean ok;

    private final String message;

    public static Reply ok(String message) {
        return new Reply(true, requireNonNull(message));
    }

    public static Reply refused(String message) {
        return new Reply(false, requireNonNull(message));
    }

    public boolean isOk() {
        return ok;
    }

    public String message() {
        return message;
    }
}
