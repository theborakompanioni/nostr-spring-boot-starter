package org.tbk.nostr.relay.nip70.interceptor;

import org.junit.jupiter.api.Test;
import org.tbk.nostr.base.Kinds;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.nips.Nip1;
import org.tbk.nostr.nips.Nip70;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.EventRequest;
import org.tbk.nostr.proto.Request;
import org.tbk.nostr.proto.Response;
import org.tbk.nostr.proto.json.JsonWriter;
import org.tbk.nostr.relay.NostrRequestContext;
import org.tbk.nostr.util.MoreEvents;

import java.security.Principal;
import java.util.ArrayList;
import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;

class ProtectedEventInterceptorTest {

    private static final SimpleSigner AUTHOR = SimpleSigner.random();

    private static final SimpleSigner OTHER = SimpleSigner.random();

    private final List<Response> responses = new ArrayList<>();

    private NostrRequestContext context(SimpleSigner... authenticated) {
        List<Principal> principals = new ArrayList<>();
        for (SimpleSigner signer : authenticated) {
            String name = signer.getPublicKey().value.toHex();
            principals.add(() -> name);
        }
        NostrRequestContext context = mock(NostrRequestContext.class, CALLS_REAL_METHODS);
        doAnswer(invocation -> responses.add(invocation.getArgument(0))).when(context).add(any());
        doReturn(principals).when(context).getAuthentications();
        return context;
    }

    private static Request eventRequest(Event event) {
        return Request.newBuilder().setEvent(EventRequest.newBuilder().setEvent(event).build()).build();
    }

    private static Event protectedEvent() {
        return MoreEvents.finalize(AUTHOR, Nip70.protect(Nip1.createTextNote(AUTHOR.getPublicKey(), "GM")));
    }

    private String rejectionMessage() {
        assertThat(responses, hasSize(1));
        assertThat(responses.getFirst().getOk().getSuccess(), is(false));
        return responses.getFirst().getOk().getMessage();
    }

    @Test
    void itShouldAcceptProtectedEventsOfAuthenticatedAuthor() {
        ProtectedEventInterceptor sut = new ProtectedEventInterceptor(true);
        assertThat(sut.preHandle(context(OTHER, AUTHOR), eventRequest(protectedEvent())), is(true));
        assertThat(responses, is(empty()));
    }

    @Test
    void itShouldRequireAuthenticationForProtectedEvents() {
        ProtectedEventInterceptor sut = new ProtectedEventInterceptor(true);
        assertThat(sut.preHandle(context(), eventRequest(protectedEvent())), is(false));
        assertThat(rejectionMessage(), startsWith("auth-required:"));
    }

    @Test
    void itShouldRestrictProtectedEventsOfOtherAuthors() {
        ProtectedEventInterceptor sut = new ProtectedEventInterceptor(true);
        assertThat(sut.preHandle(context(OTHER), eventRequest(protectedEvent())), is(false));
        assertThat(rejectionMessage(), startsWith("restricted:"));
    }

    @Test
    void itShouldBlockProtectedEventsIfAuthenticationIsNotSupported() {
        ProtectedEventInterceptor sut = new ProtectedEventInterceptor(false);
        assertThat(sut.preHandle(context(AUTHOR), eventRequest(protectedEvent())), is(false));
        assertThat(rejectionMessage(), startsWith("blocked:"));
    }

    @Test
    void itShouldAcceptUnprotectedEvents() {
        ProtectedEventInterceptor sut = new ProtectedEventInterceptor(false);
        assertThat(sut.preHandle(context(), eventRequest(MoreEvents.createFinalizedTextNote(AUTHOR, "GM"))), is(true));
        assertThat(responses, is(empty()));
    }

    @Test
    void itShouldBlockRepostsEmbeddingProtectedEvents() {
        ProtectedEventInterceptor sut = new ProtectedEventInterceptor(true);
        for (int kind : List.of(Kinds.kindRepost.getValue(), Kinds.kindGenericRepost.getValue())) {
            responses.clear();
            Event repost = MoreEvents.finalize(OTHER, Nip1.createEvent(OTHER.getPublicKey(), JsonWriter.toJson(protectedEvent()), kind));
            assertThat(sut.preHandle(context(OTHER), eventRequest(repost)), is(false));
            assertThat(rejectionMessage(), startsWith("blocked:"));
        }
    }

    @Test
    void itShouldIgnoreNonEventRequests() {
        ProtectedEventInterceptor sut = new ProtectedEventInterceptor(true);
        Request close = Request.newBuilder().setClose(org.tbk.nostr.proto.CloseRequest.newBuilder().setId("sub").build()).build();
        assertThat(sut.preHandle(context(), close), is(true));
    }
}
