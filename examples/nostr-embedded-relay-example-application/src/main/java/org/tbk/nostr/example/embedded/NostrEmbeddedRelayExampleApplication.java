package org.tbk.nostr.example.embedded;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * A guestbook with a login that also is a relay: only {@link GuestbookRelay} knows about nostr.
 */
@SpringBootApplication
public class NostrEmbeddedRelayExampleApplication {

    public static void main(String[] args) {
        SpringApplication.run(NostrEmbeddedRelayExampleApplication.class, args);
    }
}
