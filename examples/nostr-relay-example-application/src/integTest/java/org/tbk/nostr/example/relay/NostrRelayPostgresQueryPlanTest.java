package org.tbk.nostr.example.relay;

import com.google.protobuf.ByteString;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.tbk.nostr.base.IndexedTag;
import org.tbk.nostr.example.relay.domain.event.EventEntityService;
import org.tbk.nostr.example.relay.domain.event.EventEntitySpecifications;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.proto.IdList;
import org.tbk.nostr.proto.KindList;
import org.tbk.nostr.proto.TagFilter;

import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.stream.IntStream;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

/**
 * Verifies that the SQL generated for common REQ filters can be answered via the intended indexes on postgres,
 * also with generic plans (used for prepared statements after some executions), where parameter values are unknown.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(classes = NostrRelayTestConfig.class)
@ActiveProfiles({"test", "query-plan-test"})
class NostrRelayPostgresQueryPlanTest {

    private static final String TAG_INDEX = "using idx_event_tag_name_value0_prefix_created_at on event_tag";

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

    private record Plan(String sql, String plan) {
        @Override
        public String toString() {
            return sql + "\n" + plan;
        }
    }

    private Plan genericQueryPlanOf(Filter filter) {
        return genericQueryPlanOf(() -> eventEntityService.findAll(List.of(filter)));
    }

    private Plan genericQueryPlanOf(Runnable query) {
        CapturingStatementInspector.clear();
        query.run();

        List<String> eventQueries = CapturingStatementInspector.statements().stream()
                .filter(it -> it.toLowerCase(Locale.ROOT).matches("(?s)^select [^()]*? from event .*"))
                .toList();
        assertThat(String.join("\n---\n", eventQueries), eventQueries, hasSize(1));

        // replace jdbc placeholders with postgres parameters ($1, $2, ...)
        StringBuilder sql = new StringBuilder();
        int parameterIndex = 0;
        for (char c : eventQueries.getFirst().toCharArray()) {
            sql.append(c == '?' ? "$" + (++parameterIndex) : String.valueOf(c));
        }

        int parameterCount = parameterIndex;
        String plan = jdbcTemplate.execute((ConnectionCallback<String>) connection -> {
            try (Statement statement = connection.createStatement()) {
                try {
                    // the test database is (almost) empty: check that the index *can* be used
                    statement.execute("set enable_seqscan = off");
                    statement.execute("set plan_cache_mode = force_generic_plan");
                    statement.execute("prepare query_plan_test_stmt as " + sql);

                    // parameter values are irrelevant for generic plans
                    String nulls = String.join(", ", Collections.nCopies(parameterCount, "null"));
                    List<String> lines = new ArrayList<>();
                    try (ResultSet rs = statement.executeQuery("explain (costs off) execute query_plan_test_stmt(" + nulls + ")")) {
                        while (rs.next()) {
                            lines.add(rs.getString(1));
                        }
                    }
                    return String.join("\n", lines);
                } finally {
                    statement.execute("deallocate all");
                    statement.execute("reset all");
                }
            }
        });
        return new Plan(eventQueries.getFirst(), plan);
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
        assertThat(plan.toString(), plan.plan(), containsString("Index Scan " + TAG_INDEX));
        assertThat(plan.toString(), plan.plan(), containsString("Index Scan using event_pkey on event"));
        // each event once: grouped in index order
        assertThat(plan.toString(), plan.plan(), containsString("Group Key: te1_0.created_at, te1_0.event_id"));
        assertThat(plan.toString(), plan.plan(), not(containsString("Seq Scan")));
        assertThat(plan.toString(), plan.sql(), containsString("length(te1_0.name)=1"));
    }

    /**
     * A single tag value: the tags are read in index order, i.e. without sorting.
     */
    private static void assertTagsNotSorted(Plan plan) {
        assertThat(plan.toString(), plan.plan(), not(containsString("Sort Key: te1_0")));
    }

    @Test
    void itShouldUseIndexForGlobalFeed() {
        Plan plan = genericQueryPlanOf(Filter.newBuilder().setLimit(100).build());

        assertThat(plan.plan(), containsString("idx_event_created_at_id"));
        assertThat(plan.plan(), not(containsString("Sort")));
    }

    @Test
    void itShouldUseIndexForKindFeed() {
        Plan plan = genericQueryPlanOf(Filter.newBuilder().setKinds(kinds(1)).setLimit(100).build());

        assertThat(plan.plan(), anyOf(containsString("idx_event_kind_created_at_id"), containsString("idx_event_created_at_id")));
        assertThat(plan.plan(), not(containsString("Seq Scan")));
    }

    @Test
    void itShouldUseIndexForProfile() {
        Plan plan = genericQueryPlanOf(Filter.newBuilder().setAuthors(ids(1)).setKinds(kinds(0)).setLimit(1).build());

        assertThat(plan.plan(), containsString("idx_event_pubkey_kind_created_at_id"));
        assertThat(plan.plan(), not(containsString("Seq Scan")));
    }

    @Test
    void itShouldUseIndexForHomeFeed() {
        Plan plan = genericQueryPlanOf(Filter.newBuilder().setAuthors(ids(500)).setKinds(kinds(1, 6)).setLimit(500).build());

        // depending on statistics
        assertThat(plan.plan(), anyOf(containsString("idx_event_pubkey_kind_created_at_id"), containsString("idx_event_created_at_id"),
                containsString("idx_event_kind_created_at_id")));
        assertThat(plan.plan(), not(containsString("Seq Scan")));
    }

    @Test
    void itShouldUseIndexForIds() {
        Plan plan = genericQueryPlanOf(Filter.newBuilder().setIds(ids(50)).build());

        // depending on statistics: the primary key or the feed index (which contains the id)
        assertThat(plan.plan(), containsString("Index Cond: (id = ANY (ARRAY[$1, $2"));
        assertThat(plan.plan(), not(containsString("Seq Scan")));
    }

    @Test
    void itShouldUseTagIndexForThread() {
        Plan plan = genericQueryPlanOf(Filter.newBuilder().addTags(tag("e", ME)).setLimit(500).build());

        assertTagFirst(plan);
        assertTagsNotSorted(plan);
        // tag values must be passed as parameters (not inlined), so that statements and plans can be reused
        assertThat(plan.sql(), containsString(".value0,1,256) in (substr(?,1,256))"));
    }

    @Test
    void itShouldUseTagIndexForThreadWithKinds() {
        Plan plan = genericQueryPlanOf(Filter.newBuilder().addTags(tag("e", ME)).setKinds(kinds(1, 6, 7, 9735)).setLimit(500).build());

        assertTagFirst(plan);
        assertTagsNotSorted(plan);
        assertThat(plan.sql(), containsString("te1_0.kind in (?,?,?,?)"));
        assertThat(plan.sql(), not(containsString("ee1_0.kind in")));
    }

    @Test
    void itShouldUseTagIndexForNotifications() {
        Plan plan = genericQueryPlanOf(Filter.newBuilder()
                .addTags(tag("p", ME))
                .setKinds(kinds(1, 6, 7, 9735))
                .setSince(1_700_000_000L)
                .setLimit(100)
                .build());

        assertTagFirst(plan);
        assertTagsNotSorted(plan);
        assertThat(plan.plan(), containsString("(created_at >= $"));
        // kinds are checked within the index (not after fetching each tag row)
        assertThat(plan.toString(), plan.plan(), matchesPattern("(?s).*Index Cond: [^\\n]*\\(kind = ANY .*"));
    }

    @Test
    void itShouldUseTagIndexForDirectMessages() {
        Plan plan = genericQueryPlanOf(Filter.newBuilder().addTags(tag("p", ME)).setKinds(kinds(1059)).setLimit(100).build());

        assertTagFirst(plan);
        assertTagsNotSorted(plan);
    }

    @Test
    void itShouldUseTagIndexForHashtags() {
        // several values: the matching tags of all values are sorted
        assertTagFirst(genericQueryPlanOf(Filter.newBuilder().addTags(tag("t", "nostr", "bitcoin")).setKinds(kinds(1)).setLimit(50).build()));
    }

    @Test
    void itShouldUseTagIndexForAddressableReferences() {
        assertTagFirst(genericQueryPlanOf(Filter.newBuilder().addTags(tag("a", "30023:%s:article".formatted(ME))).setLimit(100).build()));
        assertTagFirst(genericQueryPlanOf(Filter.newBuilder().addTags(tag("q", ME)).setLimit(100).build()));
    }

    @Test
    void itShouldUseAuthorIndexForAddressableEvents() {
        Plan plan = genericQueryPlanOf(Filter.newBuilder()
                .setAuthors(ids(1))
                .setKinds(kinds(30023))
                .addTags(tag("d", "article"))
                .build());

        assertThat(plan.plan(), containsString("idx_event_pubkey_kind_created_at_id"));
        // the tags are looked up via index (depending on statistics, per candidate via the exact index entry)
        assertThat(plan.toString(), plan.plan(), containsString("Index Scan " + TAG_INDEX));
        assertThat(plan.toString(), plan.plan(), containsString("Index Cond: ((name = $3) AND (substr(value0, 1, 256) = substr($"));
        assertThat(plan.plan(), not(containsString("Seq Scan")));
    }

    // like NostrSupportService: the versions of an addressable event, NIP-09 deletion checks
    @Test
    void itShouldUseIndexesForTagLookupsOfAnAuthor() {
        Plan plan = genericQueryPlanOf(() -> eventEntityService.exists(EventEntitySpecifications.hasPubkey(SimpleSigner.random().getPublicKey())
                .and(EventEntitySpecifications.hasKind(30023))
                .and(EventEntitySpecifications.hasTagWithFirstValue(IndexedTag.d, "article"))));

        assertThat(plan.toString(), plan.plan(), containsString("idx_event_pubkey_kind_created_at_id"));
        // depending on statistics: the tags of each candidate via the primary key, or the exact tag index entry
        assertThat(plan.toString(), plan.plan(), anyOf(containsString("using event_tag_pkey on event_tag"), containsString(TAG_INDEX)));
        assertThat(plan.toString(), plan.plan(), not(containsString("Seq Scan")));
    }

    @Test
    void itShouldUseTagIndexForSeveralTags() {
        Plan plan = genericQueryPlanOf(Filter.newBuilder().addTags(tag("e", ME)).addTags(tag("p", OTHER)).setLimit(10).build());

        // depending on statistics, the second tag condition is checked per candidate via the primary key
        assertThat(plan.plan(), containsString("Index Scan " + TAG_INDEX));
        assertThat(plan.plan(), not(containsString("Seq Scan")));
    }
}
