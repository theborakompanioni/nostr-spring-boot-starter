package org.tbk.nostr.relay.plugin.ratelimit;

import lombok.extern.slf4j.Slf4j;
import org.springframework.core.annotation.Order;
import org.tbk.nostr.relay.plugin.Client;
import org.tbk.nostr.relay.plugin.Decision;
import org.tbk.nostr.relay.plugin.MessagePolicy;
import org.tbk.nostr.relay.plugin.MessageRequest;

import javax.annotation.Nullable;
import java.net.InetAddress;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;

/**
 * Limits events and requests (REQ, COUNT, AUTH) per IP address and, if set, events per logged-in pubkey.
 */
@Slf4j
@Order(100)
public class RateLimitPolicy implements MessagePolicy {

    private static final Decision TOO_MANY_EVENTS = Decision.rateLimited("too many events, slow down.");
    private static final Decision TOO_MANY_REQUESTS = Decision.rateLimited("too many requests, slow down.");

    // not the key of an address
    private static final String NO_ADDRESS = "none";

    private final RateLimiter eventsPerIp;
    private final RateLimiter requestsPerIp;
    @Nullable
    private final RateLimiter eventsPerPubkey;
    private final AtomicBoolean localhostWarned = new AtomicBoolean();
    private final AtomicBoolean noAddressWarned = new AtomicBoolean();

    public RateLimitPolicy(RateLimit eventsPerIp, RateLimit requestsPerIp, @Nullable RateLimit eventsPerPubkey) {
        this(eventsPerIp, requestsPerIp, eventsPerPubkey, System::nanoTime);
    }

    RateLimitPolicy(RateLimit eventsPerIp, RateLimit requestsPerIp, @Nullable RateLimit eventsPerPubkey, LongSupplier nanoTime) {
        this.eventsPerIp = new RateLimiter(eventsPerIp, nanoTime);
        this.requestsPerIp = new RateLimiter(requestsPerIp, nanoTime);
        this.eventsPerPubkey = eventsPerPubkey == null ? null : new RateLimiter(eventsPerPubkey, nanoTime);
    }

    @Override
    public Decision check(MessageRequest request) {
        if (request.client().isTrusted()) {
            return Decision.accept();
        }
        switch (request.type()) {
            case EVENT:
                return checkEvent(request.client());
            case REQ, COUNT, AUTH:
                return checkIp(request.client(), requestsPerIp) ? Decision.accept() : TOO_MANY_REQUESTS;
            default:
                return Decision.accept();
        }
    }

    private Decision checkEvent(Client client) {
        if (!checkIp(client, eventsPerIp)) {
            return TOO_MANY_EVENTS;
        }
        if (eventsPerPubkey == null) {
            return Decision.accept();
        }
        // every pubkey is charged, also if one is refused
        boolean accepted = true;
        for (var pubkey : client.authenticatedKeys()) {
            accepted &= eventsPerPubkey.tryAcquire(pubkey.value.toHex());
        }
        return accepted ? Decision.accept() : TOO_MANY_EVENTS;
    }

    private boolean checkIp(Client client, RateLimiter limiter) {
        Optional<InetAddress> address = client.address();
        if (address.isEmpty()) {
            if (noAddressWarned.compareAndSet(false, true)) {
                log.warn("Clients without an address share one limit. Behind a proxy, check the forwarded headers: "
                        + "the address must be a plain IP.");
            }
            return limiter.tryAcquire(NO_ADDRESS);
        }
        if (limiter.tryAcquire(IpKeys.keyOf(address.get()))) {
            return true;
        }
        if (address.get().isLoopbackAddress() && localhostWarned.compareAndSet(false, true)) {
            log.warn("Clients from localhost share one limit, which is used up. Behind a proxy, use forwarded headers "
                    + "(server.request.header.forwarded.strategy). For own tools, use org.tbk.nostr.relay.trusted-port. "
                    + "Users of a Tor onion service always share it.");
        }
        return false;
    }
}
