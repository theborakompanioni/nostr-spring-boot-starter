package org.tbk.nostr.example.relay.domain.event;

import com.google.protobuf.Descriptors;
import fr.acinq.bitcoin.XonlyPublicKey;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.Tuple;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.scheduling.annotation.Async;
import org.springframework.transaction.annotation.Transactional;
import org.tbk.nostr.base.EventId;
import org.tbk.nostr.base.Kinds;
import org.tbk.nostr.example.relay.NostrRelayExampleApplicationProperties;
import org.tbk.nostr.example.relay.domain.event.EventEntity.EventEntityId;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.Filter;

import java.time.Instant;
import java.util.*;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.stream.Collectors;

import static java.util.Objects.requireNonNull;

@Slf4j
@Transactional
abstract class AbstractEventEntityService implements EventEntityService {
    // NIP-01: "Newer events should appear first, and in the case of ties the event with the lowest id
    // (first in lexical order) should be first."
    private static final Sort sortByCreatedAtDesc = Sort.by(Sort.Order.desc("createdAt"), Sort.Order.asc("id.id"));

    private static final int UPDATE_CHUNK_SIZE = 500;

    private final EventEntities events;

    private final EntityManager entityManager;

    private static final Descriptors.FieldDescriptor limitFieldDescriptor = Filter.getDescriptor().findFieldByNumber(Filter.LIMIT_FIELD_NUMBER);

    private final int defaultLimit;

    AbstractEventEntityService(EventEntities events,
                               EntityManager entityManager,
                               NostrRelayExampleApplicationProperties properties) {
        requireNonNull(properties);
        this.events = requireNonNull(events);
        this.entityManager = requireNonNull(entityManager);
        this.defaultLimit = properties.getInitialQueryLimit();
    }

    @Override
    public EventEntity createEvent(Event event) {
        return events.save(new EventEntity(event));
    }

    @Override
    public Optional<EventEntity> findById(EventEntityId eventId) {
        return events.findById(eventId);
    }

    @Override
    public List<EventEntity> findAll(Specification<EventEntity> specs) {
        return events.findAll(specs);
    }

    @Override
    public boolean exists(Specification<EventEntity> specs) {
        return events.exists(specs);
    }

    /**
     * Marks matching events as deleted with a bulk update: Only the ids of the events are queried, instead of loading
     * (and then saving) whole entities including their tags.
     */
    @Override
    public List<EventId> markDeleted(XonlyPublicKey author, Specification<EventEntity> specs) {
        List<String> deletableEventIds = findIds(specs
                .and(EventEntitySpecifications.hasPubkey(author))
                .and(Specification.not(EventEntitySpecifications.hasKind(Kinds.kindDeletion)))
                .and(EventEntitySpecifications.isNotDeleted()));

        if (deletableEventIds.isEmpty()) {
            return List.of();
        }

        Instant now = Instant.now();
        for (List<String> chunk : chunked(deletableEventIds, UPDATE_CHUNK_SIZE)) {
            events.markDeleted(chunk, now);
        }

        if (log.isDebugEnabled()) {
            log.debug("Successfully marked events as deleted: {}", deletableEventIds);
        }

        return deletableEventIds.stream()
                .map(EventId::fromHex)
                .toList();
    }

    @Override
    public void markExpiresAt(EventId eventId, Instant expiresAt) {
        if (events.markExpiresAt(eventId.toHex(), EventEntity.clampExpiresAt(expiresAt)) == 0) {
            throw new EntityNotFoundException("Unable to find event with id " + eventId.toHex());
        }
    }

    /**
     * Inserts the meta info directly, instead of loading (and then saving) the whole event including its tags.
     */
    @Override
    public void addNip50MetaInfo(EventNip50MetaInfoEntity nip50EventMetaInfo) {
        if (!events.existsById(EventEntityId.of(nip50EventMetaInfo.getEventId()))) {
            throw new EntityNotFoundException("Unable to find event with id " + nip50EventMetaInfo.getEventId());
        }
        entityManager.persist(nip50EventMetaInfo);
    }

    @Override
    public int purge(Instant deletedBefore, Instant expiredBefore, int limit) {
        if (limit <= 0) {
            throw new IllegalArgumentException("'limit' must be greater than zero");
        }
        // two separate queries (instead of a single query with "or"), so that each can use its (partial) index
        Set<String> purgeableEventIds = new LinkedHashSet<>(entityManager.createQuery("""
                        select e.id.id from EventEntity e
                        where e.deletedAt < :deletedBefore and e.purgedAt is null and e.kind <> :kindDeletion""", String.class)
                .setParameter("deletedBefore", deletedBefore)
                .setParameter("kindDeletion", Kinds.kindDeletion.getValue())
                .setMaxResults(limit)
                .getResultList());

        if (purgeableEventIds.size() < limit) {
            purgeableEventIds.addAll(entityManager.createQuery("""
                            select e.id.id from EventEntity e
                            where e.expiresAt < :expiredBefore and e.purgedAt is null and e.kind <> :kindDeletion""", String.class)
                    .setParameter("expiredBefore", expiredBefore)
                    .setParameter("kindDeletion", Kinds.kindDeletion.getValue())
                    // not just the remaining number: events both deleted and expired would otherwise be counted twice,
                    // i.e. fewer than `limit` events might be purged while more are purgeable (ending the purge job early)
                    .setMaxResults(limit)
                    .getResultList());
        }

        if (purgeableEventIds.isEmpty()) {
            return 0;
        }

        long purgedAtMillis = Instant.now().toEpochMilli();
        int purged = 0;
        // native queries bypass the attribute converters: ids are bound as bytes, like they are stored
        List<byte[]> purgeableEventIdBytes = purgeableEventIds.stream()
                .limit(limit)
                .map(HexFormat.of()::parseHex)
                .toList();
        for (List<byte[]> chunk : chunked(purgeableEventIdBytes, UPDATE_CHUNK_SIZE)) {
            // dependent rows are deleted explicitly: sqlite does not enforce foreign keys unless enabled per connection,
            // and its full-text search table (a virtual table) cannot have foreign keys at all.
            entityManager.createNativeQuery("delete from event_nip50_meta_info where event_id in (:ids)")
                    .setParameter("ids", chunk)
                    .executeUpdate();
            entityManager.createNativeQuery("delete from event_tag where event_id in (:ids)")
                    .setParameter("ids", chunk)
                    .executeUpdate();
            // the event row itself is kept (as tombstone): it rejects the same event from being stored again,
            // and keeps older versions of replaceable events from being accepted again.
            purged += entityManager.createNativeQuery("update event set content = '', purged_at = :purgedAt where id in (:ids)")
                    .setParameter("purgedAt", purgedAtMillis)
                    .setParameter("ids", chunk)
                    .executeUpdate();
        }
        return purged;
    }

    private List<String> findIds(Specification<EventEntity> specs) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<String> query = cb.createQuery(String.class);
        Root<EventEntity> root = query.from(EventEntity.class);
        Predicate predicate = specs.toPredicate(root, query, cb);
        query.select(root.get("id").get("id"));
        if (predicate != null) {
            query.where(predicate);
        }
        return entityManager.createQuery(query).getResultList();
    }

    private static <T> List<List<T>> chunked(List<T> list, int size) {
        List<List<T>> chunks = new ArrayList<>((list.size() + size - 1) / size);
        for (int i = 0; i < list.size(); i += size) {
            chunks.add(list.subList(i, Math.min(list.size(), i + size)));
        }
        return chunks;
    }

    @Override
    public List<EventEntity> findAll(Collection<Filter> filters) {
        return query(filters, this::findLatest, EventEntity::getId, EventEntity::getCreatedAt);
    }

    @Override
    public List<EventEntityId> findAllIds(Collection<Filter> filters) {
        return query(filters, this::findLatestIds, IdAndCreatedAt::id, IdAndCreatedAt::createdAt).stream()
                .map(IdAndCreatedAt::id)
                .toList();
    }

    @Override
    public List<EventEntity> findAllByIds(List<EventEntityId> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        // events might have been deleted (or expired) since their ids have been queried
        Map<EventEntityId, EventEntity> byId = events.findAll(notDeletedNorExpired(EventEntitySpecifications.hasIdIn(ids.stream()
                        .map(EventEntityId::getId)
                        .toList()))).stream()
                .collect(Collectors.toMap(EventEntity::getId, it -> it, (a, b) -> a));

        return ids.stream()
                .map(byId::get)
                .filter(Objects::nonNull)
                .toList();
    }

    @Override
    public long maxResultCount(Collection<Filter> filters) {
        boolean hasFilterWithoutLimit = filters.stream().anyMatch(it -> !it.hasField(limitFieldDescriptor));
        return (hasFilterWithoutLimit ? defaultLimit : 0) + filters.stream()
                .filter(it -> it.hasField(limitFieldDescriptor))
                .mapToLong(Filter::getLimit)
                .sum();
    }

    private record IdAndCreatedAt(EventEntityId id, Instant createdAt) {
    }

    /**
     * Executes the given filters: filters without a limit are combined into a single query (with the default limit),
     * filters with a limit are executed individually. Results are merged (distinct, newest first).
     */
    private <T> List<T> query(Collection<Filter> filters,
                              BiFunction<Specification<EventEntity>, Integer, List<T>> findLatest,
                              Function<T, EventEntityId> idFn,
                              Function<T, Instant> createdAtFn) {
        Map<Boolean, List<Filter>> filtersByHasLimit = filters.stream()
                .collect(Collectors.partitioningBy(it -> it.hasField(limitFieldDescriptor)));
        List<Filter> filtersWithoutLimit = filtersByHasLimit.get(false);
        List<Filter> filtersWithLimit = filtersByHasLimit.get(true);

        List<List<T>> results = new ArrayList<>(filtersWithLimit.size() + 1);

        // filters without limits can be combined
        if (!filtersWithoutLimit.isEmpty()) {
            Specification<EventEntity> specification = Specification.anyOf(filtersWithoutLimit.stream()
                    .map(this::fromFilter)
                    .toList());
            results.add(findLatest.apply(specification, defaultLimit));
        }

        // filters with limits must have their own queries (for the custom limit to be applied)
        for (Filter filter : filtersWithLimit) {
            results.add(findLatest.apply(fromFilter(filter), filter.getLimit()));
        }

        if (results.isEmpty()) {
            return List.of();
        }
        if (results.size() == 1) {
            // already distinct and ordered by the database
            return results.getFirst();
        }

        Map<EventEntityId, T> distinctById = new LinkedHashMap<>();
        results.forEach(result -> result.forEach(it -> distinctById.putIfAbsent(idFn.apply(it), it)));

        return distinctById.values().stream()
                .sorted(Comparator.comparing(createdAtFn).reversed().thenComparing(it -> idFn.apply(it).getId()))
                .toList();
    }

    private static Specification<EventEntity> notDeletedNorExpired(Specification<EventEntity> specification) {
        return Specification.allOf(
                specification,
                EventEntitySpecifications.isNotDeleted(),
                EventEntitySpecifications.isNotExpired()
        );
    }

    /**
     * Fetches the newest events (that are neither deleted nor expired) matching the given specification.
     * Intentionally does not use {@link org.springframework.data.domain.Page}, which would issue an additional
     * (possibly expensive) "count" query whenever a page is full.
     */
    private List<EventEntity> findLatest(Specification<EventEntity> specification, int limit) {
        return events.findBy(notDeletedNorExpired(specification), q -> q.sortBy(sortByCreatedAtDesc).limit(limit).all());
    }

    /**
     * Same as {@link #findLatest(Specification, int)}, but only fetches the ids (and creation timestamps).
     */
    private List<IdAndCreatedAt> findLatestIds(Specification<EventEntity> specification, int limit) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<Tuple> query = cb.createTupleQuery();
        Root<EventEntity> root = query.from(EventEntity.class);
        Predicate predicate = notDeletedNorExpired(specification).toPredicate(root, query, cb);
        query.select(cb.tuple(root.get("id").get("id"), root.get("createdAt")));
        if (predicate != null) {
            query.where(predicate);
        }
        // must be applied after the specification, which might define an order on its own
        query.orderBy(cb.desc(root.get("createdAt")), cb.asc(root.get("id").get("id")));

        return entityManager.createQuery(query)
                .setMaxResults(limit)
                .getResultList().stream()
                .map(it -> new IdAndCreatedAt(EventEntityId.of(it.get(0, String.class)), it.get(1, Instant.class)))
                .toList();
    }

    protected Specification<EventEntity> fromFilter(Filter filter) {
        return EventEntitySpecifications.fromFilter(filter).and(search(filter));
    }

    protected abstract Specification<EventEntity> search(Filter filter);

    @Async
    @EventListener
    void on(EventEntityEvents.CreatedEvent created) {
        log.trace("Successfully saved event {}", created.eventId().getId());
    }
}
