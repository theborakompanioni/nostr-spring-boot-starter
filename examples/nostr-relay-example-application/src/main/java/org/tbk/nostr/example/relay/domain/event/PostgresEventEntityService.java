package org.tbk.nostr.example.relay.domain.event;

import jakarta.persistence.EntityManager;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.annotation.Transactional;
import org.tbk.nostr.example.relay.NostrRelayExampleApplicationProperties;

@Slf4j
@Transactional
class PostgresEventEntityService extends AbstractEventEntityService {

    PostgresEventEntityService(EventEntities events, EntityManager entityManager, NostrRelayExampleApplicationProperties properties) {
        super(events, entityManager, properties);
    }
}
