package org.tbk.nostr.relay.handler;

import org.junit.jupiter.api.Test;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.proto.KindList;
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
            .addFilters(Filter.newBuilder().setLimit(10_000).build())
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
    void itShouldNotQueryFiltersWithLimitZero() {
        NostrSupport support = mock(NostrSupport.class);

        List<Response> responses = new ArrayList<>();
        NostrRequestContext context = mock(NostrRequestContext.class);
        when(context.add(any())).thenAnswer(invocation -> responses.add(invocation.getArgument(0)));

        ReqRequest req = ReqRequest.newBuilder()
                .setId("sub0")
                .addFilters(Filter.newBuilder().setKinds(KindList.newBuilder().addValues(1)).setLimit(0).build())
                .build();
        new DefaultReqRequestHandler(support).handleReqMessage(context, req);

        verifyNoInteractions(support);
        assertThat(responses, hasSize(1));
        assertThat(responses.getFirst().getEose().getSubscriptionId(), is("sub0"));
    }

    @Test
    void itShouldOnlyQueryFiltersWithLimitGreaterThanZero() {
        NostrSupport support = mock(NostrSupport.class);
        when(support.findAll(any())).thenReturn(Flux.empty());

        NostrRequestContext context = mock(NostrRequestContext.class);
        Filter limitZero = Filter.newBuilder().setKinds(KindList.newBuilder().addValues(1)).setLimit(0).build();
        Filter limitOne = Filter.newBuilder().setKinds(KindList.newBuilder().addValues(2)).setLimit(1).build();
        ReqRequest req = ReqRequest.newBuilder().setId("sub0").addFilters(limitZero).addFilters(limitOne).build();

        new DefaultReqRequestHandler(support).handleReqMessage(context, req);

        verify(support).findAll(List.of(limitOne));
    }

    @Test
    void itShouldQueryFiltersWithoutLimit() {
        NostrSupport support = mock(NostrSupport.class);
        when(support.findAll(any())).thenReturn(Flux.empty());

        NostrRequestContext context = mock(NostrRequestContext.class);
        // e.g. a REQ that has not been read with NostrRequestReader, which sets a limit on every filter
        Filter withoutLimit = Filter.newBuilder().setKinds(KindList.newBuilder().addValues(1)).build();
        ReqRequest req = ReqRequest.newBuilder().setId("sub0").addFilters(withoutLimit).build();

        new DefaultReqRequestHandler(support).handleReqMessage(context, req);

        verify(support).findAll(List.of(withoutLimit));
    }

    @Test
    void itShouldStopFetchingEventsWhenSessionIsClosed() {
        AtomicInteger produced = new AtomicInteger();
        NostrSupport support = mock(NostrSupport.class);
        when(support.findAll(any())).thenReturn(Flux.range(0, 100_000)
                .doOnNext(it -> produced.incrementAndGet())
                .map(i -> Event.newBuilder().setCreatedAt(i).build()));

        List<Response> responses = new ArrayList<>();
        NostrRequestContext context = mock(NostrRequestContext.class);
        when(context.add(any())).thenAnswer(invocation -> {
            responses.add(invocation.getArgument(0));
            // the session is closed while the third event is added
            return responses.size() < 3;
        });

        new DefaultReqRequestHandler(support).handleReqMessage(context, REQ);

        // neither the remaining events nor EOSE are added
        assertThat(responses, hasSize(3));
        assertThat(responses.getLast().getKindCase(), is(Response.KindCase.EVENT));
        assertThat(produced.get(), is(lessThan(100_000)));
    }

    @Test
    void itShouldSendEoseForReqWithoutFilters() {
        NostrSupport support = mock(NostrSupport.class);

        List<Response> responses = new ArrayList<>();
        NostrRequestContext context = mock(NostrRequestContext.class);
        when(context.add(any())).thenAnswer(invocation -> responses.add(invocation.getArgument(0)));

        new DefaultReqRequestHandler(support).handleReqMessage(context, ReqRequest.newBuilder().setId("sub0").build());

        verifyNoInteractions(support);
        assertThat(responses, hasSize(1));
        assertThat(responses.getFirst().getEose().getSubscriptionId(), is("sub0"));
    }

    @Test
    void itShouldSendClosedOnError() {
        NostrSupport support = mock(NostrSupport.class);
        when(support.findAll(any())).thenReturn(Flux.error(new IllegalStateException("test")));

        List<Response> responses = new ArrayList<>();
        NostrRequestContext context = mock(NostrRequestContext.class);
        when(context.add(any())).thenAnswer(invocation -> responses.add(invocation.getArgument(0)));

        new DefaultReqRequestHandler(support).handleReqMessage(context, REQ);

        assertThat(responses, hasSize(1));
        assertThat(responses.getFirst().getClosed().getSubscriptionId(), is("sub0"));
        assertThat(responses.getFirst().getClosed().getMessage(), is("error: Internal error."));
    }
}
