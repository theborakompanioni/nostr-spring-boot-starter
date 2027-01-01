package org.tbk.nostr.example.embedded;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
class Guestbook {

    /**
     * A visitor of the page signed the guestbook.
     */
    record Signed(String message) {
    }

    private final JdbcTemplate jdbc;
    private final ApplicationEventPublisher events;

    Guestbook(JdbcTemplate jdbc, ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.events = events;
    }

    List<String> messages() {
        return jdbc.queryForList("SELECT message FROM guestbook ORDER BY id", String.class);
    }

    @Transactional
    void sign(String message) {
        add(message);
        events.publishEvent(new Signed(message));
    }

    void add(String message) {
        jdbc.update("INSERT INTO guestbook (message) VALUES (?)", message);
    }
}
