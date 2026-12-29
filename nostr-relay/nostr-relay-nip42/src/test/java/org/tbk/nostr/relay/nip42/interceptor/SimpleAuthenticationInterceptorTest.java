package org.tbk.nostr.relay.nip42.interceptor;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tbk.nostr.proto.*;
import org.tbk.nostr.relay.NostrRequestContext;
import org.tbk.nostr.relay.NostrWebSocketSession;
import org.tbk.nostr.relay.nip42.Nip42Support;
import org.tbk.nostr.relay.nip42.impl.SimpleAuthenticationChallenger;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SimpleAuthenticationInterceptorTest {

    private final Nip42Support support = mock(Nip42Support.class);

    private final List<Response> responses = new ArrayList<>();

    private NostrRequestContext context;

    @BeforeEach
    void setUp() {
        when(support.requiresAuthentication(any(), any())).thenReturn(Mono.just(true));
        when(support.createNewChallenge(any())).thenReturn("challenge");

        context = mock(NostrRequestContext.class);
        when(context.getSession()).thenReturn(mock(NostrWebSocketSession.class));
        when(context.getAuthenticationChallenge()).thenReturn(Optional.empty());
        doAnswer(invocation -> responses.add(invocation.getArgument(0))).when(context).add(any());
    }

    // NIP-42: clients can authenticate right away when they receive the refusal
    @Test
    void itShouldSendChallengeBeforeRefusal() {
        Request request = Request.newBuilder()
                .setReq(ReqRequest.newBuilder().setId("sub").addFilters(Filter.newBuilder().build()).build())
                .build();

        boolean proceed = new SimpleAuthenticationInterceptor(support, new SimpleAuthenticationChallenger(support))
                .preHandleUnauthenticated(context, request);

        assertThat(proceed, is(false));
        assertThat(responses.stream().map(Response::getKindCase).toList(),
                contains(Response.KindCase.AUTH, Response.KindCase.CLOSED));
        assertThat(responses.getFirst().getAuth().getChallenge(), is("challenge"));
        assertThat(responses.getLast().getClosed().getMessage(), is("auth-required: authentication required."));
    }
}
