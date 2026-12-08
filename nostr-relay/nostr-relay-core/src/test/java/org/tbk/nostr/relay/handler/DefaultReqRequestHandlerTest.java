package org.tbk.nostr.relay.handler;

import org.junit.jupiter.api.Test;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.proto.ReqRequest;
import org.tbk.nostr.proto.Response;
import org.tbk.nostr.relay.NostrRequestContext;
import org.tbk.nostr.relay.NostrSupport;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class DefaultReqRequestHandlerTest {

    private static final ReqRequest REQ = ReqRequest.newBuilder()
            .setId("sub0")
            .addFilters(Filter.newBuilder().build())
            .build();

    @Test
    void itShouldStreamEventsFollowedByEose() {
        int eventCount = 2_000;
        AtomicInteger produced = new AtomicInteger();
        NostrSupport support = mock(NostrSupport.class);
        when(support.findAll(any())).thenReturn(Flux.range(0, eventCount)
                .doOnNext(it -> produced.incrementAndGet())
                .map(i -> Event.newBuilder().setCreatedAt(i).build()));

        List<Response> responses = new ArrayList<>();
        List<Integer> producedWhenAdded = new ArrayList<>();
        NostrRequestContext context = mock(NostrRequestContext.class);
        when(context.add(any())).thenAnswer(invocation -> {
            responses.add(invocation.getArgument(0));
            producedWhenAdded.add(produced.get());
            return true;
        });

        new DefaultReqRequestHandler(support).handleReqMessage(context, REQ);

        // events are added while they are being produced, i.e. not all of them are held in memory first
        assertThat(producedWhenAdded.getFirst(), is(lessThan(eventCount)));

        assertThat(responses, hasSize(eventCount + 1));
        for (int i = 0; i < eventCount; i++) {
            assertThat(responses.get(i).getEvent().getSubscriptionId(), is("sub0"));
            assertThat(responses.get(i).getEvent().getEvent().getCreatedAt(), is((long) i));
        }
        assertThat(responses.getLast().getEose().getSubscriptionId(), is("sub0"));
    }

    @Test
    void itShouldSendNoticeOnError() {
        NostrSupport support = mock(NostrSupport.class);
        when(support.findAll(any())).thenReturn(Flux.error(new IllegalStateException("test")));

        List<Response> responses = new ArrayList<>();
        NostrRequestContext context = mock(NostrRequestContext.class);
        when(context.add(any())).thenAnswer(invocation -> responses.add(invocation.getArgument(0)));

        new DefaultReqRequestHandler(support).handleReqMessage(context, REQ);

        assertThat(responses, hasSize(1));
        assertThat(responses.getFirst().getNotice().getMessage(), is("error: Internal error."));
    }
}
