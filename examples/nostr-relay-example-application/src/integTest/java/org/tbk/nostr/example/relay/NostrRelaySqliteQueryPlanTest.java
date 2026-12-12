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
import org.tbk.nostr.example.relay.domain.event.EventEntitySpecifications;
import org.tbk.nostr.base.IndexedTag;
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
 * Verifies that the SQL generated for common REQ filters is answered via the intended indexes,
 * i.e. without scanning and sorting the whole event or tag table.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(classes = NostrRelayTestConfig.class)
@ActiveProfiles({"test", "sqlite-test", "query-plan-test"})
class NostrRelaySqliteQueryPlanTest {

    private static final String TAG_INDEX = "USING COVERING INDEX idx_event_tag_name_value0_created_at";

    private static final String ME = "00".repeat(32);

    private static final String OTHER = "11".repeat(32);

    @Autowired
    private EventEntityService eventEntityService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void setUp() {
        CapturingStatementInspector.clear();
    }

    private record Plan(String sql, List<String> lines) {
        /**
         * The plan of the outer query.
         */
        String outer() {
            return lines.stream().filter(it -> it.startsWith("0 ")).map(it -> it.substring(2)).reduce("", (a, b) -> a + b + "\n");
        }

        /**
         * The plan of the subqueries.
         */
        String subqueries() {
            return lines.stream().filter(it -> !it.startsWith("0 ")).reduce("", (a, b) -> a + b + "\n");
        }

        String all() {
            return String.join("\n", lines);
        }

        @Override
        public String toString() {
            return sql + "\n" + all();
        }
    }

    private Plan queryPlanOf(Filter filter) {
        return queryPlanOf(() -> eventEntityService.findAll(List.of(filter)));
    }

    private Plan queryPlanOf(Runnable query) {
        CapturingStatementInspector.clear();
        query.run();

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

        // "<parent> <detail>": parent 0 is the outer query
        List<String> lines = jdbcTemplate.query("explain query plan " + eventQueries.getFirst(),
                (rs, rowNum) -> rs.getInt("parent") + " " + rs.getString("detail"));
        return new Plan(eventQueries.getFirst(), lines);
    }

    private static boolean isTagQuery(String sql) {
        return sql.matches("(?s)^select [^()]*? from event_tag .*");
    }

    private static IdList ids(int count) {
        return IdList.newBuilder().addAllValues(IntStream.range(0, count)
                .mapToObj(i -> ByteString.fromHex("%064x".formatted(i)))
                .toList()).build();
    }

    private static KindList kinds(int... kinds) {
        return KindList.newBuilder().addAllValues(IntStream.of(kinds).boxed().toList()).build();
    }

    private static TagFilter tag(String name, String... values) {
        return TagFilter.newBuilder().setName(name).addAllValues(List.of(values)).build();
    }

    /**
     * Tag-first: the newest matching tags are read from the tag index, only these events are looked up by id.
     */
    private static void assertTagFirst(Plan plan) {
        assertThat(plan.toString(), plan.outer(), is("SEARCH ee1_0 USING PRIMARY KEY (id=?)\nLIST SUBQUERY 1\nUSE TEMP B-TREE FOR ORDER BY\n"));
        assertThat(plan.toString(), plan.subqueries(), containsString(TAG_INDEX));
        assertThat(plan.toString(), plan.sql(), containsString("length(te1_0.name)=1"));
        assertThat(plan.toString(), plan.sql(), containsString(" limit ?)"));
    }

    /**
     * Gathers statistics of some events (like on a real database) first: without, sqlite might prefer other indexes.
     */
    private Plan withStatistics(java.util.function.Supplier<Plan> query) {
        long now = java.time.Instant.now().getEpochSecond();
        IntStream.range(0, 20).forEach(a -> {
            Signer signer = SimpleSigner.random();
            // with distinct timestamps (like real data): otherwise, sqlite might choose a skip-scan on the feed index
            IntStream.range(0, 10).forEach(i -> eventEntityService.createEvent(MoreEvents.finalize(signer,
                    Nip1.createTextNote(signer.getPublicKey(), "GM" + i)
                            .setCreatedAt(now - a * 1000L - i * 7L)
                            .addTags(MoreTags.e(EventId.fromHex("%064x".formatted(a * 10 + i)))))));
        });
        // statistics are gathered via "PRAGMA optimize" (configured as connection init sql) once data exists
        jdbcTemplate.execute("PRAGMA optimize=0x10002");
        try {
            return query.get();
        } finally {
            // do not influence the plans of other tests
            jdbcTemplate.queryForList("SELECT name FROM sqlite_schema WHERE name LIKE 'sqlite_stat%'", String.class)
                    .forEach(it -> jdbcTemplate.execute("DELETE FROM " + it));
            jdbcTemplate.execute("ANALYZE sqlite_schema");
        }
    }

    @Test
    void itShouldUseIndexForGlobalFeed() {
        Signer signer = SimpleSigner.random();
        eventEntityService.createEvent(MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM")
                .addTags(MoreTags.p(signer.getPublicKey()))));

        Plan plan = queryPlanOf(Filter.newBuilder().setLimit(100).build());

        assertThat(CapturingStatementInspector.statements().stream().anyMatch(NostrRelaySqliteQueryPlanTest::isTagQuery), is(true));

        assertThat(plan.all(), containsString("idx_event_created_at_id"));
        assertThat(plan.all(), not(containsString("TEMP B-TREE")));
    }

    @Test
    void itShouldUseIndexForKindFeed() {
        Plan plan = queryPlanOf(Filter.newBuilder().setKinds(kinds(1)).setLimit(100).build());

        assertThat(plan.all(), containsString("idx_event_kind_created_at_id"));
        assertThat(plan.all(), not(containsString("TEMP B-TREE")));
    }

    @Test
    void itShouldUseIndexForProfile() {
        Plan plan = queryPlanOf(Filter.newBuilder().setAuthors(ids(1)).setKinds(kinds(0)).setLimit(1).build());

        assertThat(plan.all(), is("0 SEARCH ee1_0 USING INDEX idx_event_pubkey_kind_created_at_id (pubkey=? AND kind=?)"));
    }

    @Test
    void itShouldUseIndexForHomeFeed() {
        Plan plan = queryPlanOf(Filter.newBuilder().setAuthors(ids(500)).setKinds(kinds(1, 6)).setLimit(500).build());

        // depending on statistics: the events of the authors (e.g. on larger databases), or all events in feed order
        assertThat(plan.all(), anyOf(
                is("0 SEARCH ee1_0 USING INDEX idx_event_pubkey_kind_created_at_id (pubkey=? AND kind=?)\n0 USE TEMP B-TREE FOR ORDER BY"),
                is("0 SCAN ee1_0 USING INDEX idx_event_created_at_id")
        ));
    }

    @Test
    void itShouldUseIndexForIds() {
        Plan plan = queryPlanOf(Filter.newBuilder().setIds(ids(50)).build());

        assertThat(plan.all(), containsString("SEARCH ee1_0 USING PRIMARY KEY (id=?)"));
        assertThat(plan.all(), not(containsString("SCAN")));
    }

    @Test
    void itShouldUseTagIndexForThread() {
        Plan plan = queryPlanOf(Filter.newBuilder().addTags(tag("e", ME)).setLimit(500).build());

        assertTagFirst(plan);
        // a single value: the tags are read in index order, i.e. without sorting
        assertThat(plan.toString(), plan.subqueries(), not(containsString("TEMP B-TREE")));
    }

    @Test
    void itShouldUseTagIndexForThreadWithKinds() {
        Plan plan = queryPlanOf(Filter.newBuilder().addTags(tag("e", ME)).setKinds(kinds(1, 6, 7, 9735)).setLimit(500).build());

        assertTagFirst(plan);
        assertThat(plan.toString(), plan.sql(), containsString("te1_0.kind in (?,?,?,?)"));
        assertThat(plan.toString(), plan.sql(), not(containsString("ee1_0.kind in")));
        assertThat(plan.toString(), plan.subqueries(), not(containsString("TEMP B-TREE")));
    }

    @Test
    void itShouldUseTagIndexForNotifications() {
        Plan plan = queryPlanOf(Filter.newBuilder()
                .addTags(tag("p", ME))
                .setKinds(kinds(1, 6, 7, 9735))
                .setSince(1_700_000_000L)
                .setLimit(100)
                .build());

        assertTagFirst(plan);
        assertThat(plan.toString(), plan.subqueries(), containsString(TAG_INDEX + " (name=? AND value0=? AND created_at>?)"));
        assertThat(plan.toString(), plan.sql(), not(containsString("ee1_0.created_at>=")));
        assertThat(plan.toString(), plan.subqueries(), not(containsString("TEMP B-TREE")));
    }

    @Test
    void itShouldUseTagIndexForTimeRange() {
        Plan plan = queryPlanOf(Filter.newBuilder()
                .addTags(tag("p", ME))
                .setSince(1_700_000_000L)
                .setUntil(1_800_000_000L)
                .setLimit(100)
                .build());

        assertTagFirst(plan);
        assertThat(plan.toString(), plan.subqueries(), containsString(TAG_INDEX + " (name=? AND value0=? AND created_at>? AND created_at<?)"));
    }

    @Test
    void itShouldUseTagIndexForDirectMessages() {
        Plan plan = queryPlanOf(Filter.newBuilder().addTags(tag("p", ME)).setKinds(kinds(1059)).setLimit(100).build());

        assertTagFirst(plan);
        assertThat(plan.toString(), plan.subqueries(), not(containsString("TEMP B-TREE")));
    }

    @Test
    void itShouldUseTagIndexForHashtags() {
        Plan plan = queryPlanOf(Filter.newBuilder().addTags(tag("t", "nostr", "bitcoin")).setKinds(kinds(1)).setLimit(50).build());

        // several values: the matching tags of all values are sorted
        assertTagFirst(plan);
    }

    @Test
    void itShouldUseTagIndexForAddressableReferences() {
        assertTagFirst(queryPlanOf(Filter.newBuilder().addTags(tag("a", "30023:%s:article".formatted(ME))).setLimit(100).build()));
        assertTagFirst(queryPlanOf(Filter.newBuilder().addTags(tag("q", ME)).setLimit(100).build()));
    }

    @Test
    void itShouldUseTagIndexWithDefaultLimit() {
        assertTagFirst(queryPlanOf(Filter.newBuilder().addTags(tag("e", ME)).build()));
    }

    @Test
    void itShouldUseAuthorIndexForAddressableEvents() {
        Plan plan = queryPlanOf(Filter.newBuilder()
                .setAuthors(ids(1))
                .setKinds(kinds(30023))
                .addTags(tag("d", "article"))
                .build());

        assertThat(plan.all(), containsString("SEARCH ee1_0 USING INDEX idx_event_pubkey_kind_created_at_id (pubkey=? AND kind=?)"));
        // the tags of each candidate are checked via a lookup of the exact index entry
        assertThat(plan.all(), containsString("EXISTS " + TAG_INDEX + " (name=? AND value0=? AND created_at=? AND event_id=?"));
        assertThat(plan.all(), not(containsString("SCAN")));
    }

    @Test
    void itShouldLookUpExactTagIndexEntriesForAddressableEvents() {
        // like NostrSupportService#findAll(author, kind, d-tag): the versions of an addressable event
        Plan plan = queryPlanOf(() -> eventEntityService.exists(EventEntitySpecifications.hasPubkey(SimpleSigner.random().getPublicKey())
                .and(EventEntitySpecifications.hasKind(30023))
                .and(EventEntitySpecifications.hasTagWithFirstValue(IndexedTag.d, "article"))));

        assertThat(plan.all(), containsString("idx_event_pubkey_kind_created_at_id (pubkey=? AND kind=?)"));
        assertThat(plan.all(), containsString("EXISTS " + TAG_INDEX + " (name=? AND value0=? AND created_at=? AND event_id=?)"));
    }

    @Test
    void itShouldUseIdIndexForIdsWithTags() {
        Plan plan = queryPlanOf(Filter.newBuilder().setIds(ids(10)).addTags(tag("e", ME)).build());

        assertThat(plan.all(), containsString("SEARCH ee1_0 USING PRIMARY KEY (id=?)"));
        assertThat(plan.all(), containsString("EXISTS " + TAG_INDEX + " (name=? AND value0=? AND created_at=? AND event_id=?"));
        assertThat(plan.all(), not(containsString("SCAN")));
    }

    @Test
    void itShouldUseTagIndexForSeveralTags() {
        Plan plan = queryPlanOf(Filter.newBuilder().addTags(tag("e", ME)).addTags(tag("p", OTHER)).setLimit(10).build());

        assertThat(plan.all(), containsString("SEARCH ee1_0 USING PRIMARY KEY (id=?)"));
        assertThat(plan.subqueries(), stringContainsInOrder(TAG_INDEX, TAG_INDEX));
        assertThat(plan.all(), not(containsString("SCAN")));
        // not tag-first: each tag condition alone does not determine the result
        assertThat(plan.sql(), not(containsString(" limit ?)")));
    }

    @Test
    void itShouldUseTagIndexForTagsWithKindsAndStatistics() {
        Plan plan = withStatistics(() -> queryPlanOf(Filter.newBuilder().setKinds(kinds(1, 6, 7)).addTags(tag("e", ME)).setLimit(100).build()));

        assertTagFirst(plan);
    }

    @Test
    void itShouldUseAuthorIndexForAddressableEventsWithStatistics() {
        Plan plan = withStatistics(() -> queryPlanOf(Filter.newBuilder().setAuthors(ids(1)).setKinds(kinds(30023)).addTags(tag("d", "article")).build()));

        assertThat(plan.all(), containsString("SEARCH ee1_0 USING INDEX idx_event_pubkey_kind_created_at_id (pubkey=? AND kind=?)"));
        assertThat(plan.all(), not(containsString("SCAN")));
    }

    @Test
    void itShouldBindDistinctValuesOnly() {
        queryPlanOf(Filter.newBuilder().addTags(tag("p", OTHER, ME, OTHER)).setKinds(kinds(7, 1, 7)).setLimit(10).build());
        List<String> statements = List.copyOf(CapturingStatementInspector.statements());

        queryPlanOf(Filter.newBuilder().addTags(tag("p", ME, OTHER)).setKinds(kinds(1, 7)).setLimit(10).build());

        assertThat(CapturingStatementInspector.statements(), is(statements));
        assertThat(statements.getFirst(), containsString("te1_0.value0 in (?,?)"));
        assertThat(statements.getFirst(), containsString("te1_0.kind in (?,?)"));
    }
}
