package org.tbk.nostr.relay.nip42.handler;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.tbk.nostr.base.RelayUri;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.nips.Nip1;
import org.tbk.nostr.nips.Nip42;
import org.tbk.nostr.proto.AuthRequest;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.OkResponse;
import org.tbk.nostr.proto.Response;
import org.tbk.nostr.relay.NostrRequestContext;
import org.tbk.nostr.relay.NostrWebSocketSession;
import org.tbk.nostr.relay.nip42.Nip42Support;
import org.tbk.nostr.util.MoreEvents;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.security.Principal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SimpleAuthRequestHandlerTest {

    private static final SimpleSigner SIGNER = SimpleSigner.random();

    private static final Instant NOW = Instant.ofEpochSecond(1_700_000_000L);

    private static final String CHALLENGE = "challenge";

    private final Nip42Support support = mock(Nip42Support.class);

    private final List<Response> responses = new ArrayList<>();

    private final List<Principal> authentications = new ArrayList<>();

    private NostrRequestContext context;

    @BeforeEach
    void setUp() {
        Nip42Support.NostrAuthentication authentication = mock(Nip42Support.NostrAuthentication.class);
        Nip42Support.PublicKeyPrincipal principal = SIGNER::getPublicKey;
        when(authentication.getPrincipal()).thenReturn(principal);
        when(authentication.getName()).thenReturn(principal.getName());
        when(support.attemptAuthentication(any(), any())).thenReturn(Mono.just(authentication));

        NostrWebSocketSession session = mock(NostrWebSocketSession.class);
        when(session.getUri()).thenReturn(URI.create("wss://relay.example.org/"));

        context = mock(NostrRequestContext.class);
        when(context.getSession()).thenReturn(session);
        when(context.getAuthenticationChallenge()).thenReturn(Optional.of(CHALLENGE));
        doAnswer(invocation -> responses.add(invocation.getArgument(0))).when(context).add(any());
        doAnswer(invocation -> authentications.add(invocation.getArgument(0))).when(context).addAuthentication(any());
    }

    private SimpleAuthRequestHandler sut(List<String> relayHosts) {
        return sut(relayHosts, mock(ApplicationEventPublisher.class));
    }

    private SimpleAuthRequestHandler sut(List<String> relayHosts, ApplicationEventPublisher eventPublisher) {
        return new SimpleAuthRequestHandler(support, eventPublisher, Duration.ofMinutes(10),
                relayHosts, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static Event authEvent(String challenge, String relay, Instant createdAt) {
        return MoreEvents.finalize(SIGNER, Nip42.createAuthEvent(SIGNER.getPublicKey(), challenge, RelayUri.parse(relay))
                .setCreatedAt(createdAt.getEpochSecond()));
    }

    private OkResponse handle(SimpleAuthRequestHandler sut, Event event) {
        sut.handleAuthMessage(context, AuthRequest.newBuilder().setEvent(event).build());
        assertThat(responses, hasSize(1));
        return responses.getFirst().getOk();
    }

    @Test
    void itShouldAuthenticate() {
        OkResponse ok = handle(sut(List.of("relay.example.org")), authEvent(CHALLENGE, "wss://relay.example.org", NOW));
        assertThat(ok.getMessage(), ok.getSuccess(), is(true));
        assertThat(authentications, hasSize(1));
    }

    @Test
    void itShouldAnswerOnceIfAListenerFails() {
        ApplicationEventPublisher eventPublisher = event -> {
            throw new IllegalStateException("listener failed");
        };
        OkResponse ok = handle(sut(List.of("relay.example.org"), eventPublisher), authEvent(CHALLENGE, "wss://relay.example.org", NOW));
        assertThat(ok.getMessage(), ok.getSuccess(), is(true));
        assertThat(authentications, hasSize(1));
    }

    @Test
    void itShouldAcceptCreatedAtWithinMaxOffset() {
        assertThat(handle(sut(List.of("relay.example.org")), authEvent(CHALLENGE, "wss://relay.example.org", NOW.minusSeconds(600))).getSuccess(), is(true));
    }

    @Test
    void itShouldRejectCreatedAtExceedingMaxOffset() {
        OkResponse ok = handle(sut(List.of("relay.example.org")), authEvent(CHALLENGE, "wss://relay.example.org", NOW.plusSeconds(601)));
        assertThat(ok.getSuccess(), is(false));
        assertThat(ok.getMessage(), is("invalid: Created timestamp is too far off from the current time."));
        verify(support, never()).attemptAuthentication(any(), any());
    }

    @Test
    void itShouldRejectWrongChallenge() {
        OkResponse ok = handle(sut(List.of("relay.example.org")), authEvent("other", "wss://relay.example.org", NOW));
        assertThat(ok.getSuccess(), is(false));
        assertThat(ok.getMessage(), is("invalid: Challenge does not match."));
    }

    @Test
    void itShouldRejectOtherRelay() {
        OkResponse ok = handle(sut(List.of("relay.example.org")), authEvent(CHALLENGE, "wss://other.example.org", NOW));
        assertThat(ok.getSuccess(), is(false));
        assertThat(ok.getMessage(), is("invalid: Relay does not match."));
    }

    @Test
    void itShouldUseConfiguredRelayHosts() {
        SimpleAuthRequestHandler sut = sut(List.of("Public.Example.org"));

        // the host the client connected to is not accepted if relay hosts are configured
        OkResponse ok0 = handle(sut, authEvent(CHALLENGE, "wss://relay.example.org", NOW));
        assertThat(ok0.getSuccess(), is(false));
        assertThat(ok0.getMessage(), is("invalid: Relay does not match."));

        responses.clear();
        OkResponse ok1 = handle(sut, authEvent(CHALLENGE, "wss://public.example.org/", NOW));
        assertThat(ok1.getMessage(), ok1.getSuccess(), is(true));
    }

    // the host the client connected to (Host header) is controlled by the client: it must not be relied upon
    @Test
    void itShouldRequireRelayHosts() {
        IllegalArgumentException e = org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> sut(List.of()));
        assertThat(e.getMessage(), is("'relayHosts' must not be empty"));
    }

    @Test
    void itShouldRejectOtherKinds() {
        Event event = MoreEvents.finalize(SIGNER, Nip1.createTextNote(SIGNER.getPublicKey(), "GM"));
        OkResponse ok = handle(sut(List.of("relay.example.org")), event);
        assertThat(ok.getSuccess(), is(false));
        assertThat(ok.getMessage(), is("invalid: Kind must be 22242."));
    }
}
