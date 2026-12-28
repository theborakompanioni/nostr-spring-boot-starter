package org.tbk.nostr.store;

/**
 * The outcome of storing an event.
 *
 * @param seq     the internal key of the event, {@code -1} if no event is kept, as for an applied request to vanish
 * @param message a reason, if the event has not been stored
 */
public record IngestResult(Status status, long seq, String message) {

    public enum Status {
        STORED,
        /**
         * The event is already stored.
         */
        DUPLICATE,
        /**
         * A newer version of the replaceable or addressable event is stored.
         */
        OUTDATED,
        /**
         * A version with the same {@code created_at} and a lower id is stored.
         */
        OUTDATED_LOWER_ID,
        /**
         * A deletion request (NIP-09) of the author references the event.
         */
        DELETED,
        /**
         * A request to vanish (NIP-62) covers the event.
         */
        VANISHED,
        /**
         * The event has expired already (NIP-40).
         */
        EXPIRED,
        /**
         * Ephemeral events are not stored.
         */
        EPHEMERAL,
        INVALID,
        /**
         * Storing the event failed unexpectedly.
         */
        FAILED
    }

    public static IngestResult of(Status status) {
        return new IngestResult(status, -1, null);
    }

    public static IngestResult of(Status status, String message) {
        return new IngestResult(status, -1, message);
    }

    public static IngestResult stored(long seq) {
        return new IngestResult(Status.STORED, seq, null);
    }

    public boolean isStored() {
        return status == Status.STORED;
    }
}
