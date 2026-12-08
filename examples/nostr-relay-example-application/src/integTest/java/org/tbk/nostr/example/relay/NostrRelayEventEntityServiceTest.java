package org.tbk.nostr.example.relay;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.tbk.nostr.base.EventId;
import org.tbk.nostr.example.relay.domain.event.EventEntityService;
import org.tbk.nostr.identity.Signer;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.util.MoreEvents;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(classes = NostrRelayTestConfig.class)
@ActiveProfiles({"test"})
class NostrRelayEventEntityServiceTest {

    @Autowired
    private EventEntityService eventEntityService;

    @Autowired
    private DataSource dataSource;

    @Test
    void itShouldNotApplySqliteSpecificConnectionInitSql() throws SQLException {
        assertThat(dataSource.unwrap(HikariDataSource.class).getConnectionInitSql(), is(nullValue()));
    }

    @Test
    void itShouldNotMarkAnyEventDeletedWhenGivenNoEventIdsOrUris() {
        Signer signer = SimpleSigner.random();
        Event event = MoreEvents.createFinalizedTextNote(signer, "GM");
        eventEntityService.createEvent(event);

        assertThat(eventEntityService.markDeletedByEventIds(signer.getPublicKey(), List.of()), is(empty()));
        assertThat(eventEntityService.markDeletedByEventUris(signer.getPublicKey(), List.of(), Instant.now()), is(empty()));

        assertThat(eventEntityService.findById(EventId.of(event)).orElseThrow().isDeleted(), is(false));
    }
}
