package org.tbk.nostr.store.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.store.CountResult;
import org.tbk.nostr.store.IngestResult;
import org.tbk.nostr.store.IngestResult.Status;
import org.tbk.nostr.store.StoreConfig;
import org.tbk.nostr.store.StoreListener;
import org.tbk.nostr.store.StoredEvent;
import org.tbk.nostr.store.codec.EventCodec;
import org.tbk.nostr.store.codec.TagKeys;
import org.tbk.nostr.store.codec.InvalidEventException;
import org.tbk.nostr.store.codec.Hex;
import org.tbk.nostr.store.codec.Kinds;
import org.tbk.nostr.store.codec.PreparedEvent;
import org.tbk.nostr.store.query.QueryPlan;
import org.tbk.nostr.store.spi.ConnectionSource;
import org.tbk.nostr.store.spi.StoreConnection;
import org.tbk.nostr.store.spi.StoreDialect;
import org.tbk.nostr.store.spi.StoreStatement;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

/**
 * The engine-independent implementation of the store.
 */
public final class StoreOperations {
    private static final Logger log = LoggerFactory.getLogger(StoreOperations.class);

    private static final String SAVEPOINT = "SAVEPOINT nostr_event";
    private static final String RELEASE = "RELEASE SAVEPOINT nostr_event";
    private static final String ROLLBACK_TO = "ROLLBACK TO SAVEPOINT nostr_event";
    private static final long MAX_VANISH_PAUSE_MS = 1_000;

    private final StoreDialect dialect;
    private final ConnectionSource connections;
    private final StoreConfig config;
    private final Ingestor ingestor;
    private final QueryExecutor queries;
    private final List<StoreListener> listeners = new CopyOnWriteArrayList<>();
    private volatile Runnable onVanishPending = () -> {
    };

    public StoreOperations(StoreDialect dialect, ConnectionSource connections, StoreConfig config) {
        this.dialect = dialect;
        this.connections = connections;
        this.config = config;
        this.ingestor = new Ingestor(dialect, config);
        this.queries = new QueryExecutor(dialect, config);
    }

    /**
     * @param onVanishPending run after a request to vanish left events to delete
     */
    public void onVanishPending(Runnable onVanishPending) {
        this.onVanishPending = onVanishPending;
    }

    // --- writes

    public List<IngestResult> ingestAll(List<Event> events, String relayUrl) {
        String relay = relayUrl == null ? null : RelayUrls.normalize(relayUrl);

        IngestResult[] results = new IngestResult[events.size()];
        List<PreparedEvent> prepared = new ArrayList<>(events.size());
        List<Integer> positions = new ArrayList<>(events.size());
        List<StoredEvent> ephemeral = new ArrayList<>();
        // everything that needs no connection happens before the transaction
        for (int i = 0; i < events.size(); i++) {
            Event event = events.get(i);
            try {
                PreparedEvent e = EventCodec.prepare(event, config.verifyId());
                if (Kinds.isEphemeral(event.getKind())) {
                    results[i] = IngestResult.of(Status.EPHEMERAL);
                    ephemeral.add(new StoredEvent(-1, e.id(), e.pubkey(), e.createdAt(), e.kind(), e.tagsJson(),
                            e.contentJson(), e.sig(), e.expiresAt()));
                } else {
                    prepared.add(e);
                    positions.add(i);
                }
            } catch (InvalidEventException e) {
                results[i] = IngestResult.of(Status.INVALID, e.getMessage());
            }
        }

        if (!prepared.isEmpty()) {
            try {
                Ingestor.Outcome outcome = connections.write(c -> ingest(c, prepared, positions, relay, results));
                // never before the commit
                if (!outcome.stored.isEmpty() || outcome.vanishPending) {
                    connections.afterCommit(() -> {
                        outcome.stored.forEach(it -> publish(it, true));
                        if (outcome.vanishPending) {
                            onVanishPending.run();
                        }
                    });
                }
            } catch (EventFailedException e) {
                // its result says so
            }
        }
        if (!ephemeral.isEmpty()) {
            connections.afterCommit(() -> ephemeral.forEach(it -> publish(it, true)));
        }
        return Arrays.asList(results);
    }

    private Ingestor.Outcome ingest(StoreConnection c, List<PreparedEvent> events, List<Integer> positions,
                                    String relay, IngestResult[] results) {
        Ingestor.Outcome outcome = new Ingestor.Outcome();

        // all authors of a batch are locked in sorted order
        TreeSet<byte[]> authors = new TreeSet<>(Arrays::compareUnsigned);
        for (PreparedEvent event : events) {
            authors.add(event.pubkey());
            if (event.kind() == Kinds.GIFT_WRAP) {
                // also the recipients: they may delete the wrap, or vanish, at the same time
                authors.addAll(Ingestor.recipients(event));
            }
        }
        dialect.lockAuthors(c, List.copyOf(authors));

        Long relayId = relay == null ? null : ingestor.relayId(c, relay);

        // in a batch, each event gets a savepoint: one failure does not void the others
        boolean savepoints = events.size() > 1;
        for (int i = 0; i < events.size(); i++) {
            int stored = outcome.stored.size();
            if (savepoints) {
                c.execute(SAVEPOINT);
            }
            try {
                results[positions.get(i)] = ingestor.ingest(c, events.get(i), relayId, outcome);
                if (savepoints) {
                    c.execute(RELEASE);
                }
            } catch (RuntimeException e) {
                log.warn("Could not store event: {}", e.getMessage());
                results[positions.get(i)] = IngestResult.of(Status.FAILED, e.getMessage());
                if (!savepoints) {
                    // the only event: the transaction is rolled back as a whole
                    throw new EventFailedException(e);
                }
                c.execute(ROLLBACK_TO);
                c.execute(RELEASE);
                while (outcome.stored.size() > stored) {
                    outcome.stored.removeLast();
                }
            }
        }
        return outcome;
    }

    private static final class EventFailedException extends RuntimeException {
        EventFailedException(RuntimeException cause) {
            super(cause);
        }
    }

    public int deleteByIds(Collection<byte[]> ids) {
        if (ids.isEmpty()) {
            return 0;
        }
        return connections.write(c -> {
            List<Long> seqs = new ArrayList<>();
            for (byte[] id : ids) {
                StoreStatement select = c.prepare(Sql.SEQ_BY_ID).bindBytes(1, id);
                try {
                    if (select.step()) {
                        seqs.add(select.getLong(1));
                    }
                } finally {
                    select.reset();
                }
            }
            return ingestor.deleteEvents(c, seqs).size();
        });
    }

    public int purgeExpired(int limit) {
        return purgeExpired(config.now(), limit);
    }

    public int purgeExpired(long expiredBefore, int limit) {
        String sql = config.deletionRequestsExpire() ? Sql.EXPIRED : Sql.EXPIRED_EXCEPT_DELETIONS;
        return deleteInChunks(limit, (c, chunk) -> c.prepare(sql).bindLong(1, expiredBefore).bindLong(2, chunk));
    }

    public int deleteCreatedBefore(long createdAt, int limit) {
        return deleteInChunks(limit, (c, chunk) -> c.prepare(Sql.CREATED_BEFORE).bindLong(1, createdAt).bindLong(2, chunk));
    }

    private interface SeqSelect {
        StoreStatement bind(StoreConnection connection, int limit);
    }

    /**
     * Deletes the selected events in several transactions, so that none of them is long.
     */
    private int deleteInChunks(int limit, SeqSelect select) {
        int total = 0;
        while (total < limit) {
            int chunk = Math.min(config.deleteChunkSize(), limit - total);
            int deleted = connections.write(c -> {
                List<Long> seqs = new ArrayList<>();
                StoreStatement statement = select.bind(c, chunk);
                try {
                    while (statement.step()) {
                        seqs.add(statement.getLong(1));
                    }
                } finally {
                    statement.reset();
                }
                return ingestor.deleteEvents(c, seqs).size();
            });
            total += deleted;
            if (deleted < chunk) {
                break;
            }
        }
        return total;
    }

    /**
     * Deletes what is left of vanished pubkeys, one chunk per transaction.
     *
     * @param stop asked between the chunks
     */
    public void continuePendingVanishes(BooleanSupplier stop) {
        List<byte[]> pending = connections.read(c -> {
            List<byte[]> rows = new ArrayList<>();
            StoreStatement select = c.prepare(Sql.VANISH_PENDING);
            try {
                while (select.step()) {
                    rows.add(select.getBytes(1));
                }
            } finally {
                select.reset();
            }
            return rows;
        });
        for (byte[] pubkey : pending) {
            try {
                continueVanish(pubkey, stop);
            } catch (RuntimeException e) {
                // stays pending and is tried again: the others must not wait for it
                log.warn("Could not finish the request to vanish of {}", Hex.encode(pubkey), e);
            }
        }
    }

    private void continueVanish(byte[] pubkey, BooleanSupplier stop) {
        boolean done = false;
        while (!done && !stop.getAsBoolean()) {
            long start = System.nanoTime();
            done = connections.write(c -> {
                dialect.lockAuthors(c, List.of(pubkey));
                return ingestor.continueVanish(c, pubkey);
            });
            if (!done) {
                // other writers get as much time as the chunk took: back to back, the chunks starve them on sqlite
                pause(Math.min((System.nanoTime() - start) / 1_000_000, MAX_VANISH_PAUSE_MS));
            }
        }
    }

    private static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // --- reads

    public List<StoredEvent> query(Collection<Filter> filters) {
        List<QueryPlan> plans = queries.plan(filters);
        if (plans.stream().allMatch(it -> it instanceof QueryPlan.Empty)) {
            return List.of();
        }
        return connections.read(c -> queries.query(c, plans));
    }

    public CountResult count(Collection<Filter> filters) {
        // limits do not count, not even a limit of zero
        List<QueryPlan> plans = queries.plan(filters.stream().map(it -> it.toBuilder().clearLimit().build()).toList());
        return connections.read(c -> queries.count(c, plans));
    }

    public Optional<StoredEvent> findById(byte[] id) {
        long now = config.now();
        return connections.read(c -> {
            StoreStatement select = c.prepare(Sql.EVENT_BY_ID).bindBytes(1, id);
            try {
                return select.step() ? Optional.of(Rows.event(select)) : Optional.<StoredEvent>empty();
            } finally {
                select.reset();
            }
        }).filter(it -> !it.isExpired(now));
    }

    public Optional<StoredEvent> findByAddress(byte[] pubkey, int kind, String identifier) {
        long now = config.now();
        byte[] dKey = TagKeys.valueKey(Kinds.isAddressable(kind) ? identifier : "");
        return connections.read(c -> {
            StoreStatement select = c.prepare(Sql.EVENT_BY_ADDRESS).bindBytes(1, pubkey).bindLong(2, kind).bindBytes(3, dKey);
            try {
                return select.step() ? Optional.of(Rows.event(select)) : Optional.<StoredEvent>empty();
            } finally {
                select.reset();
            }
        }).filter(it -> !it.isExpired(now));
    }

    public boolean isDeleted(Event event) {
        PreparedEvent prepared = EventCodec.prepare(event, false);
        long now = config.now();
        return connections.read(c -> ingestor.isDeleted(c, prepared, now));
    }

    public boolean isVanished(byte[] pubkey) {
        return connections.read(c -> {
            StoreStatement select = c.prepare(Sql.VANISH_UNTIL).bindBytes(1, pubkey);
            try {
                return select.step();
            } finally {
                select.reset();
            }
        });
    }

    public List<String> findRelays(byte[] id) {
        return connections.read(c -> {
            List<String> urls = new ArrayList<>();
            StoreStatement select = c.prepare(Sql.RELAYS_OF_EVENT).bindBytes(1, id);
            try {
                while (select.step()) {
                    urls.add(select.getText(1));
                }
            } finally {
                select.reset();
            }
            return urls;
        });
    }

    // --- listeners

    public void addListener(StoreListener listener) {
        listeners.add(listener);
    }

    public void removeListener(StoreListener listener) {
        listeners.remove(listener);
    }

    public void publish(StoredEvent event, boolean local) {
        for (StoreListener listener : listeners) {
            try {
                listener.onEvent(event, local);
            } catch (RuntimeException e) {
                log.warn("Listener failed on event: {}", e.getMessage());
            }
        }
    }
}
