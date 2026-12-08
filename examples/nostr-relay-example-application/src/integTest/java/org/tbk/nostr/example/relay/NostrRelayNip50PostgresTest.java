package org.tbk.nostr.example.relay;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.tbk.nostr.template.NostrTemplate;

import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.is;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(classes = NostrRelayTestConfig.class)
@ActiveProfiles({"test", "nip50-postgres-test"})
class NostrRelayNip50PostgresTest {

    @Autowired
    private NostrTemplate nostrTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void itShouldComputeSearchVectorOnInsert() {
        NostrRelayNip50TestBase.itShouldSearchForEventSuccessfully0(nostrTemplate);

        Integer rows = jdbcTemplate.queryForObject("select count(*) from event_nip50_meta_info", Integer.class);
        assertThat(rows, is(greaterThan(0)));

        Integer rowsWithoutVectorOrWithContent = jdbcTemplate.queryForObject("""
                select count(*) from event_nip50_meta_info
                where event_nip50_meta_info is null or searchable_content <> ''
                """, Integer.class);
        assertThat(rowsWithoutVectorOrWithContent, is(0));

        // the vector must be computed BEFORE INSERT (an AFTER INSERT trigger would write every row twice)
        List<String> triggers = jdbcTemplate.queryForList("""
                select tgname from pg_trigger
                where tgrelid = 'event_nip50_meta_info'::regclass and not tgisinternal
                """, String.class);
        assertThat(triggers, contains("before_insert_event_nip50_meta_info_trigger"));

        // bit 1 (value 2) of tgtype is TRIGGER_TYPE_BEFORE
        Integer tgtype = jdbcTemplate.queryForObject("""
                select tgtype from pg_trigger where tgname = 'before_insert_event_nip50_meta_info_trigger'
                """, Integer.class);
        assertThat(tgtype & 2, is(2));
    }

    @Test
    void itShouldSearchForEventSuccessfully0() {
        NostrRelayNip50TestBase.itShouldSearchForEventSuccessfully0(nostrTemplate);
    }

    @Test
    void itShouldSearchForEventSuccessfully1() {
        NostrRelayNip50TestBase.itShouldSearchForEventSuccessfully1(nostrTemplate);
    }

    @Test
    void itShouldSearchForEventSuccessfully2Stemming() {
        NostrRelayNip50TestBase.itShouldSearchForEventSuccessfully2Stemming(nostrTemplate);
    }
}
