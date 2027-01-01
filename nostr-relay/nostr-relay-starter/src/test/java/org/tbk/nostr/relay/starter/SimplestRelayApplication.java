package org.tbk.nostr.relay.starter;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * All it takes to be a relay: the two starters, and {@code org.tbk.nostr.store.url}.
 */
@SpringBootApplication
public class SimplestRelayApplication {

    public static void main(String[] args) {
        SpringApplication.run(SimplestRelayApplication.class, args);
    }
}
