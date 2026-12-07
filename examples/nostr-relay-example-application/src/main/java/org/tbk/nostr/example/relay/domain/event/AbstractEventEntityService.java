package org.tbk.nostr.example.relay.domain.event;

import com.google.protobuf.Descriptors;
import fr.acinq.bitcoin.XonlyPublicKey;
import jakarta.persistence.EntityNotFoundException;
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
import java.util.stream.Collectors;

import static java.util.Objects.requireNonNull;

@Slf4j
@Transactional
abstract class AbstractEventEntityService implements EventEntityService {
    private static final Sort sortByCreatedAtDesc = Sort.by(Sort.Direction.DESC, "createdAt");

    private static final Comparator<EventEntity> compareByCreatedAtDesc = Comparator.
            <EventEntity>comparingLong(it -> it.getCreatedAt().getEpochSecond())
            .reversed();

    private final EventEntities events;

    private static final Descriptors.FieldDescriptor limitFieldDescriptor = Filter.getDescriptor().findFieldByNumber(Filter.LIMIT_FIELD_NUMBER);

    private final int defaultLimit;

    AbstractEventEntityService(EventEntities events,
                               NostrRelayExampleApplicationProperties properties) {
        requireNonNull(properties);
        this.events = requireNonNull(events);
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

    @Override
    public List<EventId> markDeleted(XonlyPublicKey author, Specification<EventEntity> specs) {
        List<EventEntity> deletableEvents = events.findAll(specs
                .and(EventEntitySpecifications.hasPubkey(author))
                .and(Specification.not(EventEntitySpecifications.hasKind(Kinds.kindDeletion)))
                .and(EventEntitySpecifications.isNotDeleted()));

        Instant now = Instant.now();
        List<EventEntity> deletabledEntities = events.saveAll(deletableEvents.stream().map(it -> it.markDeleted(now)).toList());

        return deletabledEntities.stream()
                .map(it -> EventId.fromHex(it.getId().getId()))
                .toList();
    }

    @Override
    public EventEntity markExpiresAt(EventId eventId, Instant expiresAt) {
        EventEntity entity = events.findById(EventEntityId.of(eventId.toHex()))
                .orElseThrow(() -> new EntityNotFoundException("Unable to find event with id " + eventId.toHex()));

        return events.save(entity.markExpiresAt(expiresAt));
    }

    @Override
    public EventEntity addNip50MetaInfo(EventNip50MetaInfoEntity nip50EventMetaInfo) {
        EventEntity entity = events.findById(EventEntityId.of(nip50EventMetaInfo.getEventId()))
                .orElseThrow(() -> new EntityNotFoundException("Unable to find event with id " + nip50EventMetaInfo.getEventId()));

        return events.save(entity.addNip50MetaInfo(nip50EventMetaInfo));
    }

    @Override
    public List<EventEntity> findAll(Collection<Filter> filters) {
        Map<Boolean, List<Filter>> filtersByHasLimit = filters.stream()
                .collect(Collectors.partitioningBy(it -> it.hasField(limitFieldDescriptor)));
        List<Filter> filtersWithoutLimit = filtersByHasLimit.get(false);
        List<Filter> filtersWithLimit = filtersByHasLimit.get(true);

        List<List<EventEntity>> results = new ArrayList<>(filtersWithLimit.size() + 1);

        // filters without limits can be combined
        if (!filtersWithoutLimit.isEmpty()) {
            Specification<EventEntity> specification = Specification.anyOf(filtersWithoutLimit.stream()
                    .map(this::fromFilter)
                    .toList());
            results.add(findLatest(specification, defaultLimit));
        }

        // filters with limits must have their own queries (for the custom limit to be applied)
        for (Filter filter : filtersWithLimit) {
            results.add(findLatest(fromFilter(filter), filter.getLimit()));
        }

        if (results.size() == 1) {
            // already distinct and ordered by the database
            return results.getFirst();
        }

        Map<EventEntityId, EventEntity> distinctById = new LinkedHashMap<>();
        results.forEach(result -> result.forEach(it -> distinctById.putIfAbsent(it.getId(), it)));

        return distinctById.values().stream()
                .sorted(compareByCreatedAtDesc)
                .toList();
    }

    /**
     * Fetches the newest events (that are neither deleted nor expired) matching the given specification.
     * Intentionally does not use {@link org.springframework.data.domain.Page}, which would issue an additional
     * (possibly expensive) "count" query whenever a page is full.
     */
    private List<EventEntity> findLatest(Specification<EventEntity> specification, int limit) {
        Specification<EventEntity> spec = Specification.allOf(
                specification,
                EventEntitySpecifications.isNotDeleted(),
                EventEntitySpecifications.isNotExpired()
        );
        return events.findBy(spec, q -> q.sortBy(sortByCreatedAtDesc).limit(limit).all());
    }

    protected Specification<EventEntity> fromFilter(Filter filter) {
        return EventEntitySpecifications.fromFilter(filter, tagValueIndex()).and(search(filter));
    }

    protected abstract Specification<EventEntity> search(Filter filter);

    protected abstract EventEntitySpecifications.TagValueIndex tagValueIndex();

    @Async
    @EventListener
    void on(EventEntityEvents.CreatedEvent created) {
        log.trace("Successfully saved event {}", created.eventId().getId());
    }

    @Async
    @EventListener
    void on(EventEntityEvents.MarkDeletedEvent markDeleted) {
        log.debug("Successfully marked event as deleted: {} ", markDeleted.eventId().getId());
    }
}
