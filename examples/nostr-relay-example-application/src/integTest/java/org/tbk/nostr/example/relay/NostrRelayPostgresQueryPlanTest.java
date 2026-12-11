package org.tbk.nostr.example.relay;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.tbk.nostr.example.relay.domain.event.EventEntityService;
import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.proto.KindList;
import org.tbk.nostr.proto.TagFilter;

import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

/**
 * Verifies that the SQL generated for REQ filters can be answered via the intended indexes on postgres,
 * also with generic plans (used for prepared statements after some executions), where parameter values are unknown.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(classes = NostrRelayTestConfig.class)
@ActiveProfiles({"test", "query-plan-test"})
class NostrRelayPostgresQueryPlanTest {

    @Autowired
    private EventEntityService eventEntityService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void setUp() {
        CapturingStatementInspector.clear();
    }

    private String genericQueryPlanOf(Filter filter) {
        eventEntityService.findAll(List.of(filter));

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
        return jdbcTemplate.execute((ConnectionCallback<String>) connection -> {
            try (Statement statement = connection.createStatement()) {
                try {
                    // the test database is (almost) empty: check that the index *can* be used
                    statement.execute("set enable_seqscan = off");
                    statement.execute("set plan_cache_mode = force_generic_plan");
                    statement.execute("prepare query_plan_test_stmt as " + sql);

                    // parameter values are irrelevant for generic plans
                    String nulls = String.join(", ", Collections.nCopies(parameterCount, "null"));
                    List<String> lines = new ArrayList<>();
                    try (ResultSet rs = statement.executeQuery("explain execute query_plan_test_stmt(" + nulls + ")")) {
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
    }

    @Test
    void itShouldUseIndexForTags() {
        String plan = genericQueryPlanOf(Filter.newBuilder()
                .addTags(TagFilter.newBuilder().setName("p").addValues("00".repeat(32)).addValues("11".repeat(32)))
                .setLimit(100)
                .build());

        assertThat(plan, containsString("idx_event_tag_name_value0_prefix"));
        // tag values must be passed as parameters (not inlined), so that statements and plans can be reused
        assertThat(CapturingStatementInspector.statements(), hasItem(containsString(".value0,1,256) in (substr(?,1,256),substr(?,1,256))")));
        // depending on table statistics (other tests insert events), the planner either probes events by
        // primary key or walks them in created_at order and semi-joins the matching tags - both are fine
        assertThat(plan, anyOf(containsString("event_pkey"), containsString("idx_event_created_at_id")));
        assertThat(plan, not(containsString("Seq Scan")));
    }

    @Test
    void itShouldUseIndexForKindFeed() {
        String plan = genericQueryPlanOf(Filter.newBuilder().setKinds(KindList.newBuilder().addValues(1)).setLimit(100).build());

        assertThat(plan, anyOf(containsString("idx_event_kind_created_at_id"), containsString("idx_event_created_at_id")));
        assertThat(plan, not(containsString("Seq Scan")));
    }

    @Test
    void itShouldUseIndexForGlobalFeed() {
        String plan = genericQueryPlanOf(Filter.newBuilder().setLimit(100).build());

        assertThat(plan, containsString("idx_event_created_at_id"));
        assertThat(plan, not(containsString("Sort")));
    }
}
