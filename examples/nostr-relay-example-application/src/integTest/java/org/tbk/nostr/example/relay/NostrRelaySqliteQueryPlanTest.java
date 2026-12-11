package org.tbk.nostr.example.relay;

import com.google.protobuf.ByteString;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.tbk.nostr.base.EventId;
import org.tbk.nostr.example.relay.domain.event.EventEntityService;
import org.tbk.nostr.identity.Signer;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.nips.Nip1;
import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.proto.IdList;
import org.tbk.nostr.proto.KindList;
import org.tbk.nostr.proto.TagFilter;
import org.tbk.nostr.util.MoreEvents;
import org.tbk.nostr.util.MoreTags;

import java.util.List;
import java.util.Locale;
import java.util.stream.IntStream;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

/**
 * Verifies that the SQL generated for REQ filters is answered via the intended indexes,
 * i.e. without scanning and sorting the whole event table.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(classes = NostrRelayTestConfig.class)
@ActiveProfiles({"test", "sqlite-test", "query-plan-test"})
class NostrRelaySqliteQueryPlanTest {

    private static final ByteString SOME_ID = ByteString.fromHex("00".repeat(32));

    @Autowired
    private EventEntityService eventEntityService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void setUp() {
        CapturingStatementInspector.clear();
    }

    private String queryPlanOf(Filter filter) {
        eventEntityService.findAll(List.of(filter));

        List<String> eventQueries = CapturingStatementInspector.statements().stream()
                .filter(it -> it.toLowerCase(Locale.ROOT).startsWith("select"))
                .filter(it -> it.matches("(?s)^select [^()]*? from event .*"))
                .toList();
        assertThat(String.join("\n---\n", eventQueries), eventQueries, hasSize(1));

        // tags must be loaded by the ids of the fetched events - not by repeating the query without its limit
        List<String> tagQueries = CapturingStatementInspector.statements().stream()
                .filter(NostrRelaySqliteQueryPlanTest::isTagQuery)
                .toList();
        tagQueries.forEach(it -> assertThat(it, not(containsString(" from event "))));

        String plan = String.join("\n", jdbcTemplate.query("explain query plan " + eventQueries.getFirst(),
                (rs, rowNum) -> rs.getString("detail")));
        return plan;
    }

    private static boolean isTagQuery(String sql) {
        return sql.matches("(?s)^select [^()]*? from event_tag .*");
    }

    @Test
    void itShouldUseIndexForGlobalFeed() {
        Signer signer = SimpleSigner.random();
        eventEntityService.createEvent(MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM")
                .addTags(MoreTags.p(signer.getPublicKey()))));
        CapturingStatementInspector.clear();

        String plan = queryPlanOf(Filter.newBuilder().setLimit(100).build());

        assertThat(CapturingStatementInspector.statements().stream().anyMatch(NostrRelaySqliteQueryPlanTest::isTagQuery), is(true));

        assertThat(plan, containsString("idx_event_created_at_id"));
        assertThat(plan, not(containsString("TEMP B-TREE")));
    }

    @Test
    void itShouldUseIndexForKindFeed() {
        String plan = queryPlanOf(Filter.newBuilder().setKinds(KindList.newBuilder().addValues(1)).setLimit(100).build());

        assertThat(plan, containsString("idx_event_kind_created_at_id"));
        assertThat(plan, not(containsString("TEMP B-TREE")));
    }

    @Test
    void itShouldUseIndexForAuthors() {
        String plan = queryPlanOf(Filter.newBuilder().setAuthors(IdList.newBuilder().addValues(SOME_ID)).setKinds(KindList.newBuilder().addValues(1)).build());

        assertThat(plan, containsString("idx_event_pubkey_kind_created_at_id"));
    }

    @Test
    void itShouldUseIndexForTags() {
        String plan = queryPlanOf(Filter.newBuilder()
                .addTags(TagFilter.newBuilder().setName("p").addValues("00".repeat(32)).addValues("11".repeat(32)))
                .setLimit(100)
                .build());

        assertThat(plan, containsString("idx_event_tag_name_value0"));
        assertThat(plan, containsString("USING PRIMARY KEY (id=?)"));
        assertThat(plan, not(containsString("SCAN ee1_0")));
    }

    @Test
    void itShouldUseIndexForTagsWithAuthors() {
        String plan = queryPlanOf(Filter.newBuilder()
                .setAuthors(IdList.newBuilder().addValues(SOME_ID))
                .setKinds(KindList.newBuilder().addValues(30023))
                .addTags(TagFilter.newBuilder().setName("d").addValues(""))
                .build());

        assertThat(plan, containsString("idx_event_pubkey_kind_created_at_id"));
        assertThat(plan, not(containsString("SCAN ee1_0")));
    }

    @Test
    void itShouldUseIndexForTagsWithKinds() {
        // without statistics, sqlite prefers the kind index (and scans all events of the given kinds).
        // statistics are gathered via "PRAGMA optimize" (configured as connection init sql) once data exists.
        Signer signer = SimpleSigner.random();
        // with distinct timestamps (like real data): otherwise, sqlite might choose a skip-scan on the feed index
        long now = java.time.Instant.now().getEpochSecond();
        IntStream.range(0, 200).forEach(i -> eventEntityService.createEvent(MoreEvents.finalize(signer,
                Nip1.createTextNote(signer.getPublicKey(), "GM" + i)
                        .setCreatedAt(now - i * 7L)
                        .addTags(MoreTags.e(EventId.fromHex("%064x".formatted(i)))))));
        jdbcTemplate.execute("PRAGMA optimize=0x10002");
        CapturingStatementInspector.clear();

        String plan;
        try {
            plan = queryPlanOf(Filter.newBuilder()
                    .setKinds(KindList.newBuilder().addValues(1).addValues(6).addValues(7))
                    .addTags(TagFilter.newBuilder().setName("e").addValues("00".repeat(32)))
                    .setLimit(100)
                    .build());
        } finally {
            // do not influence the plans of other tests
            jdbcTemplate.queryForList("SELECT name FROM sqlite_schema WHERE name LIKE 'sqlite_stat%'", String.class)
                    .forEach(it -> jdbcTemplate.execute("DELETE FROM " + it));
            jdbcTemplate.execute("ANALYZE sqlite_schema");
        }

        assertThat(plan, containsString("idx_event_tag_name_value0"));
        assertThat(plan, not(containsString("SCAN ee1_0")));
        assertThat(plan, containsString("USING PRIMARY KEY (id=?)"));
    }
}
