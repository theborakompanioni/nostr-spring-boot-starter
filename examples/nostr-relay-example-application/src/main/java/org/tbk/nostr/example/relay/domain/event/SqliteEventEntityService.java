package org.tbk.nostr.example.relay.domain.event;

import jakarta.persistence.EntityManager;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.transaction.annotation.Transactional;
import org.tbk.nostr.example.relay.NostrRelayExampleApplicationProperties;
import org.tbk.nostr.example.relay.impl.nip50.Nip50SearchTerm;
import org.tbk.nostr.proto.Filter;

@Slf4j
@Transactional
class SqliteEventEntityService extends AbstractEventEntityService {

    SqliteEventEntityService(EventEntities events, EntityManager entityManager, NostrRelayExampleApplicationProperties properties) {
        super(events, entityManager, properties);
    }

    @Override
    protected Specification<EventEntity> search(Filter filter) {
        return Nip50SearchTerm.from(filter)
                .map(EventEntitySpecifications::searchSqlite)
                .orElseGet(EventEntitySpecifications::empty);
    }

    @Override
    protected EventEntitySpecifications.TagValueIndex tagValueIndex() {
        return EventEntitySpecifications.TagValueIndex.PLAIN;
    }
}
