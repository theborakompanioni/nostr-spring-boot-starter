package org.tbk.nostr.relay.nip42.handler;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.authentication.InternalAuthenticationServiceException;
import org.springframework.security.authentication.event.InteractiveAuthenticationSuccessEvent;
import org.springframework.security.core.AuthenticationException;
import org.tbk.nostr.base.EventId;
import org.tbk.nostr.base.Kinds;
import org.tbk.nostr.base.RelayUri;
import org.tbk.nostr.nips.Nip42;
import org.tbk.nostr.proto.AuthRequest;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.OkResponse;
import org.tbk.nostr.proto.Response;
import org.tbk.nostr.relay.NostrRequestContext;
import org.tbk.nostr.relay.handler.AuthRequestHandler;
import org.tbk.nostr.relay.nip42.Nip42Support;
import org.tbk.nostr.util.MorePublicKeys;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import static java.util.Objects.requireNonNull;

/**
 * Handles {@code AUTH} messages (NIP-42).
 *
 * <p>Verifies that the event is of kind 22242, that its {@code created_at} is close to the current time, that its
 * {@code challenge} tag matches the challenge sent to the client, and that the host of its {@code relay} tag matches
 * one of the configured (public) hosts of the relay. The host the client connected to (Host header) is not taken into
 * account: it is controlled by the client, i.e. would allow replaying auth events created for other relays. A client may authenticate multiple public keys: all of them stay authenticated, also if a later attempt fails.
 */
@Slf4j
public class SimpleAuthRequestHandler implements AuthRequestHandler {

    private final Nip42Support nip42Support;

    private final ApplicationEventPublisher eventPublisher;

    private final Duration maxTimestampOffset;

    private final Set<String> relayHosts;

    private final Clock clock;

    /**
     * @param relayHosts the (public) hosts of this relay - must not be empty
     */
    public SimpleAuthRequestHandler(Nip42Support nip42Support, ApplicationEventPublisher eventPublisher, Collection<String> relayHosts) {
        this(nip42Support, eventPublisher, Duration.ofMinutes(10), relayHosts, Clock.systemUTC());
    }

    /**
     * @param maxTimestampOffset the maximum difference between {@code created_at} of an auth event and the current time
     * @param relayHosts         the (public) hosts of this relay - must not be empty
     */
    public SimpleAuthRequestHandler(Nip42Support nip42Support,
                                    ApplicationEventPublisher eventPublisher,
                                    Duration maxTimestampOffset,
                                    Collection<String> relayHosts,
                                    Clock clock) {
        this.nip42Support = requireNonNull(nip42Support);
        this.eventPublisher = requireNonNull(eventPublisher);
        this.maxTimestampOffset = requireNonNull(maxTimestampOffset);
        this.relayHosts = relayHosts.stream()
                .map(it -> it.toLowerCase(Locale.ROOT))
                .collect(Collectors.toUnmodifiableSet());
        if (this.relayHosts.isEmpty()) {
            throw new IllegalArgumentException("'relayHosts' must not be empty");
        }
        this.clock = requireNonNull(clock);
    }

    @Override
    public void handleAuthMessage(NostrRequestContext context, AuthRequest request) {
        Event authEvent = request.getEvent();

        if (log.isTraceEnabled()) {
            log.trace("handleAuthMessage for event '{}' and pubkey '{}'",
                    EventId.of(authEvent).toHex(),
                    MorePublicKeys.fromEvent(authEvent).value.toHex());
        }

        Nip42Support.NostrAuthentication authentication;
        try {
            checkAuthEvent(context, authEvent);

            authentication = nip42Support.attemptAuthentication(context, authEvent)
                    .blockOptional()
                    .orElseThrow(() -> new InternalAuthenticationServiceException("error: Provider error."));

            if (log.isTraceEnabled()) {
                log.trace("Authentication success for principal '{}' (is_authenticated := {})",
                        authentication.getPrincipal().getName(),
                        authentication.isAuthenticated());
            }

            context.addAuthentication(authentication);
        } catch (RuntimeException e) {
            log.debug("Error during authentication for event '{}' and pubkey '{}': {}",
                    EventId.of(authEvent).toHex(),
                    MorePublicKeys.fromEvent(authEvent).value.toHex(),
                    e.getMessage());

            String errorMessage = switch (e) {
                case AuthenticationException ae -> ae.getMessage();
                default -> "error: Unknown error.";
            };

            context.add(Response.newBuilder()
                    .setOk(OkResponse.newBuilder()
                            .setEventId(authEvent.getId())
                            .setSuccess(false)
                            .setMessage(errorMessage)
                            .build())
                    .build());
            return;
        }

        context.add(Response.newBuilder()
                .setOk(OkResponse.newBuilder()
                        .setEventId(authEvent.getId())
                        .setSuccess(true)
                        .build())
                .build());

        try {
            this.eventPublisher.publishEvent(new InteractiveAuthenticationSuccessEvent(authentication, this.getClass()));
        } catch (RuntimeException e) {
            // the client is authenticated already
            log.warn("Listener failed on successful authentication: {}", e.getMessage());
        }
    }

    private void checkAuthEvent(NostrRequestContext context, Event authEvent) throws AuthenticationException {
        if (!Nip42.isAuthEvent(authEvent)) {
            throw new AuthenticationServiceException("invalid: Kind must be %d.".formatted(Kinds.kindClientAuthentication.getValue()));
        }

        Instant now = clock.instant();
        Instant createdAt = Instant.ofEpochSecond(authEvent.getCreatedAt());
        if (Duration.between(createdAt, now).abs().compareTo(maxTimestampOffset) > 0) {
            throw new AuthenticationServiceException("invalid: Created timestamp is too far off from the current time.");
        }

        String expectedChallenge = context.getAuthenticationChallenge()
                .orElseThrow(() -> new AuthenticationServiceException("invalid: No challenge has been issued."));

        String givenChallenge = Nip42.getChallenge(authEvent)
                .orElseThrow(() -> new AuthenticationServiceException("invalid: Missing challenge."));

        if (!expectedChallenge.equals(givenChallenge)) {
            throw new AuthenticationServiceException("invalid: Challenge does not match.");
        }

        String givenRelayHost = findRelay(authEvent)
                .map(RelayUri::getUri)
                .map(URI::getHost)
                .map(it -> it.toLowerCase(Locale.ROOT))
                .orElseThrow(() -> new AuthenticationServiceException("invalid: Missing relay."));

        if (!relayHosts.contains(givenRelayHost)) {
            throw new AuthenticationServiceException("invalid: Relay does not match.");
        }
    }

    private static Optional<RelayUri> findRelay(Event authEvent) {
        try {
            return Nip42.getRelay(authEvent);
        } catch (Exception e) {
            return Optional.empty();
        }
    }
}
