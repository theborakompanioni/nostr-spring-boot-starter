package org.tbk.nostr.store.internal;

import org.tbk.nostr.proto.TagValue;
import org.tbk.nostr.store.IngestResult;
import org.tbk.nostr.store.IngestResult.Status;
import org.tbk.nostr.store.StoreConfig;
import org.tbk.nostr.store.StoreException;
import org.tbk.nostr.store.StoredEvent;
import org.tbk.nostr.store.codec.EventCodec;
import org.tbk.nostr.store.codec.Hex;
import org.tbk.nostr.store.codec.Kinds;
import org.tbk.nostr.store.codec.PreparedEvent;
import org.tbk.nostr.store.codec.TagKeys;
import org.tbk.nostr.store.spi.StoreConnection;
import org.tbk.nostr.store.spi.StoreDialect;
import org.tbk.nostr.store.spi.StoreStatement;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The ingest transaction: everything an event causes is applied in the transaction that stores it.
 *
 * <p>The caller holds the lock of the author (see {@link StoreDialect#lockAuthors}).
 */
final class Ingestor {
    private static final int MAX_ATTEMPTS = 3;

    private final StoreDialect dialect;
    private final StoreConfig config;

    Ingestor(StoreDialect dialect, StoreConfig config) {
        this.dialect = dialect;
        this.config = config;
    }

    // how far a request to vanish may be dated ahead of the store's clock (wrong clocks): beyond that it would
    // refuse the events the author publishes in the meantime
    static final long VANISH_MAX_SECONDS_AHEAD = 600;

    /**
     * What a transaction did, for what follows its commit.
     */
    static final class Outcome {
        final List<StoredEvent> stored = new ArrayList<>();
        boolean vanishPending;
    }

    IngestResult ingest(StoreConnection c, PreparedEvent e, Long relayId, Outcome outcome) {
        long now = config.now();
        if (e.expiresAt() != null && e.expiresAt() <= now) {
            return IngestResult.of(Status.EXPIRED);
        }
        if (config.applyVanishRequests()) {
            if (e.kind() == Kinds.VANISH) {
                return applyVanish(c, e, outcome);
            }
            if (isVanished(c, e)) {
                return IngestResult.of(Status.VANISHED);
            }
        }
        if (e.kind() != Kinds.DELETION && isDeleted(c, e, now)) {
            return IngestResult.of(Status.DELETED);
        }

        long seq = -1;
        if (e.dKey() == null) {
            seq = insert(c, Sql.INSERT_REGULAR, e, now);
            if (seq < 0) {
                if (relayId != null) {
                    recordRelay(c, seqOf(c, e.id()), relayId, now);
                }
                return IngestResult.of(Status.DUPLICATE);
            }
        } else {
            for (int attempt = 0; attempt < MAX_ATTEMPTS && seq < 0; attempt++) {
                Version current = currentVersion(c, e.pubkey(), e.kind(), e.dKey());
                if (current != null) {
                    if (Arrays.equals(current.id, e.id())) {
                        if (relayId != null) {
                            recordRelay(c, current.seq, relayId, now);
                        }
                        return IngestResult.of(Status.DUPLICATE);
                    }
                    // an expired version is as good as none
                    if (current.expiresAt == null || current.expiresAt > now) {
                        if (current.createdAt > e.createdAt()) {
                            return IngestResult.of(Status.OUTDATED);
                        }
                        if (current.createdAt == e.createdAt() && Arrays.compareUnsigned(current.id, e.id()) < 0) {
                            return IngestResult.of(Status.OUTDATED_LOWER_ID);
                        }
                    }
                    deleteEvent(c, current.seq);
                }
                seq = insert(c, Sql.INSERT_ADDRESSED, e, now);
            }
            if (seq < 0) {
                throw new StoreException("Could not store the current version of an address");
            }
        }

        dialect.insertTags(c, e.tagKeys(), e.kind(), e.createdAt(), seq, e.expiresAt());
        if (relayId != null) {
            recordRelay(c, seq, relayId, now);
        }
        if (e.kind() == Kinds.DELETION) {
            applyDeletion(c, e, seq);
        }

        outcome.stored.add(new StoredEvent(seq, e.id(), e.pubkey(), e.createdAt(), e.kind(), e.tagsJson(),
                e.contentJson(), e.sig(), e.expiresAt()));
        return IngestResult.stored(seq);
    }

    private long insert(StoreConnection c, String sql, PreparedEvent e, long now) {
        StoreStatement insert = c.prepare(sql)
                .bindLong(1, e.createdAt())
                .bindLong(2, now);
        if (e.expiresAt() == null) {
            insert.bindNull(3);
        } else {
            insert.bindLong(3, e.expiresAt());
        }
        insert.bindLong(4, e.kind()).bindBytes(5, e.id()).bindBytes(6, e.pubkey()).bindBytes(7, e.sig());
        if (e.dKey() == null) {
            insert.bindNull(8);
        } else {
            insert.bindBytes(8, e.dKey());
        }
        insert.bindText(9, e.tagsJson()).bindText(10, e.contentJson());
        try {
            return insert.step() ? insert.getLong(1) : -1;
        } finally {
            insert.reset();
        }
    }

    // --- NIP-62

    private boolean isVanished(StoreConnection c, PreparedEvent e) {
        Long until = vanishUntil(c, e.pubkey());
        if (until != null && e.createdAt() <= until) {
            return true;
        }
        if (e.kind() == Kinds.GIFT_WRAP) {
            // the vanish removed the deletion requests of the recipient: only this keeps deleted wraps out
            for (byte[] recipient : recipients(e)) {
                Long recipientUntil = vanishUntil(c, recipient);
                if (recipientUntil != null && e.createdAt() <= recipientUntil) {
                    return true;
                }
            }
        }
        return false;
    }

    private Long vanishUntil(StoreConnection c, byte[] pubkey) {
        StoreStatement select = c.prepare(Sql.VANISH_UNTIL).bindBytes(1, pubkey);
        try {
            return select.step() ? select.getLong(1) : null;
        } finally {
            select.reset();
        }
    }

    private IngestResult applyVanish(StoreConnection c, PreparedEvent e, Outcome outcome) {
        if (e.createdAt() > config.now() + VANISH_MAX_SECONDS_AHEAD) {
            return IngestResult.of(Status.INVALID, "created_at is in the future.");
        }
        Long until = vanishUntil(c, e.pubkey());
        if (until != null && until >= e.createdAt()) {
            return IngestResult.of(Status.DUPLICATE);
        }
        StoreStatement upsert = c.prepare(Sql.VANISH_UPSERT).bindBytes(1, e.pubkey()).bindLong(2, e.createdAt());
        try {
            upsert.execute();
        } finally {
            upsert.reset();
        }
        // the row above already blocks re-broadcast: what is left is deleted in further transactions
        outcome.vanishPending |= !continueVanish(c, e.pubkey());
        return IngestResult.stored(-1);
    }

    /**
     * Deletes the next chunk of events of a vanished pubkey.
     *
     * @return whether nothing is left to delete
     */
    boolean continueVanish(StoreConnection c, byte[] pubkey) {
        Long until = vanishUntil(c, pubkey);
        if (until == null) {
            return true;
        }
        int chunk = config.deleteChunkSize();
        if (deleteVanished(c, pubkey, until, chunk) >= chunk) {
            // a full chunk was found: there may be more
            return false;
        }
        StoreStatement done = c.prepare(Sql.VANISH_DONE).bindBytes(1, pubkey);
        try {
            done.execute();
        } finally {
            done.reset();
        }
        return true;
    }

    /**
     * Deletes at most {@code limit} events of a vanished pubkey and gift wraps addressed to it, up to the given time.
     *
     * @return the number of events found: some may have been deleted by someone else in the meantime
     */
    private int deleteVanished(StoreConnection c, byte[] pubkey, long until, int limit) {
        List<Long> seqs = new ArrayList<>();
        StoreStatement events = c.prepare(Sql.VANISH_AUTHOR_EVENTS).bindBytes(1, pubkey).bindLong(2, until).bindLong(3, limit);
        try {
            while (events.step()) {
                seqs.add(events.getLong(1));
            }
        } finally {
            events.reset();
        }
        deleteEvents(c, seqs);
        if (seqs.size() >= limit) {
            return seqs.size();
        }

        byte[] wrapKey = TagKeys.tagKey('p', Hex.encode(pubkey));
        List<long[]> wraps = new ArrayList<>();
        StoreStatement select = c.prepare(Sql.VANISH_GIFT_WRAPS).bindBytes(1, wrapKey).bindLong(2, until).bindLong(3, limit - seqs.size());
        try {
            while (select.step()) {
                wraps.add(new long[]{select.getLong(1), select.getLong(2)});
            }
        } finally {
            select.reset();
        }
        List<Long> deleted = deleteEvents(c, wraps.stream().map(it -> it[1]).toList());
        for (long[] wrap : wraps) {
            if (!deleted.contains(wrap[1])) {
                // an index entry without event: remove it, or it would be found again and again
                dialect.deleteTags(c, List.of(wrapKey), Kinds.GIFT_WRAP, wrap[0], wrap[1]);
            }
        }
        return seqs.size() + wraps.size();
    }

    // --- NIP-09

    /**
     * Returns whether a deletion request refuses the event: one of the author referencing its id, or - for
     * replaceable and addressable events - its address, if the request is not older than the event.
     */
    boolean isDeleted(StoreConnection c, PreparedEvent e, long time) {
        // an expiration of -1 is before any other
        long now = config.deletionRequestsExpire() ? time : -1;
        byte[] idKey = TagKeys.tagKey('e', Hex.encode(e.id()));
        List<byte[]> requesters = new ArrayList<>();
        requesters.add(e.pubkey());
        if (e.kind() == Kinds.GIFT_WRAP) {
            // NIP-59: the recipient may delete a gift wrap (signed by a one-time key)
            requesters.addAll(recipients(e));
        }
        for (byte[] requester : requesters) {
            StoreStatement select = c.prepare(Sql.TOMBSTONE_BY_ID).bindBytes(1, idKey).bindBytes(2, requester).bindLong(3, now);
            try {
                if (select.step()) {
                    return true;
                }
            } finally {
                select.reset();
            }
        }
        List<byte[]> addressKeys = new ArrayList<>();
        List<String> coordinates = coordinates(e);
        coordinates.forEach(it -> addressKeys.add(TagKeys.tagKey('a', it)));
        if (!coordinates.isEmpty()) {
            addressKeys.add(deletedVersionKey(coordinates.getLast()));
        }
        for (byte[] addressKey : addressKeys) {
            StoreStatement select = c.prepare(Sql.TOMBSTONE_BY_ADDRESS)
                    .bindBytes(1, addressKey)
                    .bindLong(2, e.createdAt())
                    .bindBytes(3, e.pubkey())
                    .bindLong(4, now);
            try {
                if (select.step()) {
                    return true;
                }
            } finally {
                select.reset();
            }
        }
        return false;
    }

    /**
     * The values of {@code a} tags referencing the event: {@code <kind>:<pubkey>:<d>} for addressable events,
     * {@code <kind>:<pubkey>} and {@code <kind>:<pubkey>:} for replaceable ones.
     */
    static List<String> coordinates(PreparedEvent e) {
        String prefix = e.kind() + ":" + Hex.encode(e.pubkey());
        if (Kinds.isAddressable(e.kind())) {
            return List.of(prefix + ":" + EventCodec.identifier(e.event().getTagsList()));
        }
        if (Kinds.isReplaceable(e.kind())) {
            return List.of(prefix, prefix + ":");
        }
        return List.of();
    }

    /**
     * The key of the index entry a deletion request gets when it deletes the current version of an address by id:
     * the entry carries the {@code created_at} of that version, so that older versions are refused like the
     * deleted one. The zero byte keeps it apart from the keys of tags.
     */
    static byte[] deletedVersionKey(String coordinate) {
        byte[] tagKey = TagKeys.tagKey('a', coordinate);
        byte[] key = new byte[tagKey.length + 1];
        System.arraycopy(tagKey, 0, key, 1, tagKey.length);
        return key;
    }

    private void applyDeletion(StoreConnection c, PreparedEvent request, long requestSeq) {
        String signer = Hex.encode(request.pubkey());
        Set<String> ids = new LinkedHashSet<>();
        Set<String> addresses = new LinkedHashSet<>();
        for (TagValue tag : request.event().getTagsList()) {
            if (tag.getValuesCount() > 0) {
                if ("e".equals(tag.getName())) {
                    ids.add(tag.getValues(0));
                } else if ("a".equals(tag.getName())) {
                    addresses.add(tag.getValues(0));
                }
            }
        }

        for (String hex : ids) {
            byte[] id = Hex.decodeOrNull(hex, 32);
            if (id != null) {
                deleteTarget(c, id, request, signer, requestSeq);
            }
        }
        for (String address : addresses) {
            deleteAddress(c, address, request, signer);
        }
    }

    private void deleteTarget(StoreConnection c, byte[] id, PreparedEvent request, String signerHex, long requestSeq) {
        long seq;
        byte[] pubkey;
        int kind;
        long createdAt;
        StoreStatement select = c.prepare(Sql.EVENT_REF_BY_ID).bindBytes(1, id);
        try {
            if (!select.step()) {
                return;
            }
            seq = select.getLong(1);
            pubkey = select.getBytes(2);
            kind = (int) select.getLong(3);
            createdAt = select.getLong(4);
        } finally {
            select.reset();
        }
        // deleting a deletion request has no effect
        if (kind == Kinds.DELETION) {
            return;
        }
        boolean own = Arrays.equals(pubkey, request.pubkey());
        boolean wrapOfSigner = !own && kind == Kinds.GIFT_WRAP
                               && tagExists(c, TagKeys.tagKey('p', signerHex), kind, createdAt, seq);
        if (own || wrapOfSigner) {
            String tags = deleteEventReturningTags(c, seq);
            if (own && tags != null && Kinds.hasAddress(kind)) {
                String d = Kinds.isAddressable(kind) ? EventCodec.identifier(EventCodec.parseTags(tags)) : "";
                byte[] key = deletedVersionKey(kind + ":" + signerHex + ":" + d);
                dialect.insertTags(c, List.of(key), Kinds.DELETION, createdAt, requestSeq, request.expiresAt());
            }
        }
    }

    private void deleteAddress(StoreConnection c, String address, PreparedEvent request, String signerHex) {
        // <kind>:<pubkey>[:<d>]
        int first = address.indexOf(':');
        if (first <= 0) {
            return;
        }
        int second = address.indexOf(':', first + 1);
        String pubkey = second < 0 ? address.substring(first + 1) : address.substring(first + 1, second);
        if (!pubkey.equals(signerHex)) {
            return;
        }
        int kind;
        try {
            kind = Integer.parseInt(address.substring(0, first));
        } catch (NumberFormatException e) {
            return;
        }
        if (!Kinds.hasAddress(kind)) {
            return;
        }
        String d = Kinds.isAddressable(kind) && second >= 0 ? address.substring(second + 1) : "";
        Version current = currentVersion(c, request.pubkey(), kind, TagKeys.valueKey(d));
        // only versions up to the request
        if (current != null && current.createdAt <= request.createdAt()) {
            deleteEvent(c, current.seq);
        }
    }

    private boolean tagExists(StoreConnection c, byte[] tagKey, int kind, long createdAt, long seq) {
        StoreStatement select = c.prepare(Sql.TAG_EXISTS).bindBytes(1, tagKey).bindLong(2, kind).bindLong(3, createdAt).bindLong(4, seq);
        try {
            return select.step();
        } finally {
            select.reset();
        }
    }

    static List<byte[]> recipients(PreparedEvent e) {
        List<byte[]> recipients = new ArrayList<>();
        for (TagValue tag : e.event().getTagsList()) {
            if ("p".equals(tag.getName()) && tag.getValuesCount() > 0) {
                byte[] pubkey = Hex.decodeOrNull(tag.getValues(0), 32);
                if (pubkey != null) {
                    recipients.add(pubkey);
                }
            }
        }
        return recipients;
    }

    // --- shared

    private record Version(long seq, byte[] id, long createdAt, Long expiresAt) {
    }

    private Version currentVersion(StoreConnection c, byte[] pubkey, int kind, byte[] dKey) {
        StoreStatement select = c.prepare(Sql.CURRENT_VERSION).bindBytes(1, pubkey).bindLong(2, kind).bindBytes(3, dKey);
        try {
            if (!select.step()) {
                return null;
            }
            return new Version(select.getLong(1), select.getBytes(2), select.getLong(3), select.isNull(4) ? null : select.getLong(4));
        } finally {
            select.reset();
        }
    }

    private long seqOf(StoreConnection c, byte[] id) {
        StoreStatement select = c.prepare(Sql.SEQ_BY_ID).bindBytes(1, id);
        try {
            return select.step() ? select.getLong(1) : -1;
        } finally {
            select.reset();
        }
    }

    /**
     * Deletes an event, its index entries (computed from its tags) and the relays it was seen on.
     */
    boolean deleteEvent(StoreConnection c, long seq) {
        return deleteEventReturningTags(c, seq) != null;
    }

    /**
     * Like {@link #deleteEvent}, for several events: the relays they were seen on are deleted at once.
     *
     * @return the events deleted (others may have been deleted by someone else in the meantime)
     */
    List<Long> deleteEvents(StoreConnection c, List<Long> seqs) {
        List<Long> deleted = new ArrayList<>();
        for (long seq : seqs) {
            if (deleteEventRow(c, seq) != null) {
                deleted.add(seq);
            }
        }
        dialect.deleteSeenOn(c, deleted.stream().mapToLong(Long::longValue).toArray());
        return deleted;
    }

    /**
     * @return the tags of the deleted event, {@code null} if there was none
     */
    private String deleteEventReturningTags(StoreConnection c, long seq) {
        String tags = deleteEventRow(c, seq);
        if (tags != null) {
            dialect.deleteSeenOn(c, new long[]{seq});
        }
        return tags;
    }

    /**
     * Deletes an event and its index entries, not the relays it was seen on.
     *
     * @return the tags of the deleted event, {@code null} if there was none
     */
    private String deleteEventRow(StoreConnection c, long seq) {
        int kind;
        long createdAt;
        String tags;
        StoreStatement delete = c.prepare(Sql.DELETE_EVENT).bindLong(1, seq);
        try {
            if (!delete.step()) {
                return null;
            }
            kind = (int) delete.getLong(1);
            createdAt = delete.getLong(2);
            tags = delete.getText(3);
        } finally {
            delete.reset();
        }
        if (kind == Kinds.DELETION) {
            // by seq: the versions it deleted by id are not among its tags
            StoreStatement entries = c.prepare(Sql.DELETE_TAGS_OF_DELETION).bindLong(1, seq);
            try {
                entries.execute();
            } finally {
                entries.reset();
            }
        } else {
            dialect.deleteTags(c, EventCodec.tagKeys(EventCodec.parseTags(tags)), kind, createdAt, seq);
        }
        return tags;
    }

    // --- seen-on relays

    long relayId(StoreConnection c, String url) {
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            StoreStatement select = c.prepare(Sql.RELAY_ID).bindText(1, url);
            try {
                if (select.step()) {
                    return select.getLong(1);
                }
            } finally {
                select.reset();
            }
            StoreStatement insert = c.prepare(Sql.RELAY_INSERT).bindText(1, url);
            try {
                if (insert.step()) {
                    return insert.getLong(1);
                }
            } finally {
                insert.reset();
            }
        }
        throw new StoreException("Could not store relay " + url);
    }

    private void recordRelay(StoreConnection c, long seq, long relayId, long now) {
        if (seq < 0) {
            return;
        }
        StoreStatement insert = c.prepare(Sql.EVENT_RELAY_INSERT).bindLong(1, seq).bindLong(2, relayId).bindLong(3, now);
        try {
            insert.execute();
        } finally {
            insert.reset();
        }
    }
}
