package org.tbk.nostr.relay.handler;

import com.google.protobuf.ByteString;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.EventRequest;
import org.tbk.nostr.proto.OkResponse;
import org.tbk.nostr.proto.Response;
import org.tbk.nostr.relay.NostrRequestContext;
import org.tbk.nostr.relay.NostrSupport;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class DefaultEventRequestHandlerTest {

    private static Event event(int kind, int id) {
        return Event.newBuilder()
                .setId(ByteString.fromHex("%064x".formatted(id)))
                .setKind(kind)
                .build();
    }

    private static OkResponse handle(DefaultEventRequestHandler sut, NostrRequestContext context, Event event) {
        List<Response> responses = new ArrayList<>();
        when(context.add(any())).thenAnswer(invocation -> responses.add(invocation.getArgument(0)));

        sut.handleEventMessage(context, EventRequest.newBuilder().setEvent(event).build());

        assertThat(responses, hasSize(1));
        return responses.getFirst().getOk();
    }

    @Test
    void itShouldAcceptEphemeralEventsWithoutStoringThem() {
        NostrSupport support = mock(NostrSupport.class);
        NostrRequestContext context = mock(NostrRequestContext.class);
        Event event = event(20_000, 1);

        OkResponse ok = handle(new DefaultEventRequestHandler(support), context, event);

        assertThat(ok.getSuccess(), is(true));
        assertThat(ok.getMessage(), is(""));
        verify(context).setHandledEvent(event);
        verifyNoInteractions(support);
    }

    @ParameterizedTest
    @ValueSource(ints = {20_000, 20_001, 25_000, 29_999})
    void itShouldNotStoreEventsOfEphemeralKinds(int kind) {
        NostrSupport support = mock(NostrSupport.class);
        NostrRequestContext context = mock(NostrRequestContext.class);
        Event event = event(kind, 1);

        OkResponse ok = handle(new DefaultEventRequestHandler(support), context, event);

        assertThat(ok.getEventId(), is(event.getId()));
        assertThat(ok.getSuccess(), is(true));
        verify(context).setHandledEvent(event);
        verifyNoInteractions(support);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 10_000, 19_999, 30_000, 39_999})
    void itShouldStoreEventsOfOtherKinds(int kind) {
        Event event = event(kind, 1);
        NostrSupport support = mock(NostrSupport.class);
        when(support.createEvent(event)).thenReturn(Mono.just(OkResponse.newBuilder()
                .setEventId(event.getId())
                .setSuccess(true)
                .build()));

        handle(new DefaultEventRequestHandler(support), mock(NostrRequestContext.class), event);

        verify(support).createEvent(event);
    }

    /**
     * Ephemeral events are not stored, hence cannot be recognized as duplicates: an ephemeral event sent again is
     * accepted and passed on again (clients are expected to deduplicate events by id).
     */
    @Test
    void itShouldAcceptAndPassOnEphemeralEventsSentAgain() {
        NostrSupport support = mock(NostrSupport.class);
        DefaultEventRequestHandler sut = new DefaultEventRequestHandler(support);
        Event event = event(20_000, 1);

        handle(sut, mock(NostrRequestContext.class), event);

        NostrRequestContext context = mock(NostrRequestContext.class);
        OkResponse ok = handle(sut, context, event);

        assertThat(ok.getSuccess(), is(true));
        assertThat(ok.getMessage(), is(""));
        verify(context).setHandledEvent(event);
        verifyNoInteractions(support);
    }

    /**
     * Authentication events are of an ephemeral kind, but must never be passed on (NIP-42).
     */
    @Test
    void itShouldRejectAuthenticationEvents() {
        NostrSupport support = mock(NostrSupport.class);
        NostrRequestContext context = mock(NostrRequestContext.class);
        Event event = event(22_242, 1);

        OkResponse ok = handle(new DefaultEventRequestHandler(support), context, event);

        assertThat(ok.getEventId(), is(event.getId()));
        assertThat(ok.getSuccess(), is(false));
        assertThat(ok.getMessage(), org.hamcrest.Matchers.startsWith("invalid: "));
        verify(context, never()).setHandledEvent(any());
        verifyNoInteractions(support);
    }

    @Test
    void itShouldStoreOtherEvents() {
        Event event = event(1, 1);
        NostrSupport support = mock(NostrSupport.class);
        when(support.createEvent(event)).thenReturn(Mono.just(OkResponse.newBuilder()
                .setEventId(event.getId())
                .setSuccess(true)
                .build()));
        NostrRequestContext context = mock(NostrRequestContext.class);

        OkResponse ok = handle(new DefaultEventRequestHandler(support), context, event);

        assertThat(ok.getSuccess(), is(true));
        verify(support).createEvent(event);
        verify(context).setHandledEvent(event);
    }
}
