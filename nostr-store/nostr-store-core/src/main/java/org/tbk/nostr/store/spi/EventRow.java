package org.tbk.nostr.store.spi;

/**
 * An entry of an ordering index: the position of an event in a result.
 */
public record EventRow(long createdAt, long seq) implements Comparable<EventRow> {

    /**
     * Newest first.
     */
    @Override
    public int compareTo(EventRow other) {
        int byCreatedAt = Long.compare(other.createdAt, createdAt);
        return byCreatedAt != 0 ? byCreatedAt : Long.compare(other.seq, seq);
    }
}
