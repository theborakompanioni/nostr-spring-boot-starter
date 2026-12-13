package org.tbk.nostr.relay.interceptor;

import org.junit.jupiter.api.Test;
import org.tbk.nostr.proto.*;
import org.tbk.nostr.relay.NostrRequestContext;

import java.util.ArrayList;
import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class SearchUnsupportedInterceptorTest {

    private final SearchUnsupportedInterceptor sut = new SearchUnsupportedInterceptor();

    private final List<Response> responses = new ArrayList<>();

    private NostrRequestContext context() {
        NostrRequestContext context = mock(NostrRequestContext.class);
        when(context.add(any())).thenAnswer(invocation -> responses.add(invocation.getArgument(0)));
        return context;
    }

    private static Request req(Filter... filters) {
        return Request.newBuilder()
                .setReq(ReqRequest.newBuilder().setId("sub0").addAllFilters(List.of(filters)).build())
                .build();
    }

    private static Request count(Filter... filters) {
        return Request.newBuilder()
                .setCount(CountRequest.newBuilder().setId("count0").addAllFilters(List.of(filters)).build())
                .build();
    }

    @Test
    void itShouldAllowFiltersWithoutSearch() {
        assertThat(sut.preHandle(context(), req(Filter.newBuilder().setKinds(KindList.newBuilder().addValues(1)).build())), is(true));
        assertThat(sut.preHandle(context(), count(Filter.newBuilder().setKinds(KindList.newBuilder().addValues(1)).build())), is(true));
        assertThat(responses, is(empty()));
    }

    @Test
    void itShouldRefuseReqWithSearch() {
        Request request = req(Filter.newBuilder().setKinds(KindList.newBuilder().addValues(1)).build(), Filter.newBuilder().setSearch("nostr").build());

        assertThat(sut.preHandle(context(), request), is(false));

        assertThat(responses, hasSize(1));
        assertThat(responses.getFirst().getKindCase(), is(Response.KindCase.CLOSED));
        assertThat(responses.getFirst().getClosed().getSubscriptionId(), is("sub0"));
        assertThat(responses.getFirst().getClosed().getMessage(), is("error: Search (NIP-50) is not supported."));
    }

    @Test
    void itShouldRefuseCountWithSearch() {
        assertThat(sut.preHandle(context(), count(Filter.newBuilder().setSearch("nostr").build())), is(false));

        assertThat(responses, hasSize(1));
        assertThat(responses.getFirst().getClosed().getSubscriptionId(), is("count0"));
    }

    @Test
    void itShouldIgnoreOtherRequests() {
        NostrRequestContext context = mock(NostrRequestContext.class);
        Request close = Request.newBuilder()
                .setClose(CloseRequest.newBuilder().setId("sub0").build())
                .build();

        assertThat(sut.preHandle(context, close), is(true));
        verifyNoInteractions(context);
    }
}
