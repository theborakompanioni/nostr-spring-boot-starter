package org.tbk.nostr.example.relay;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.tbk.nostr.template.NostrTemplate;

import static org.hamcrest.MatcherAssert.assertThat;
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
