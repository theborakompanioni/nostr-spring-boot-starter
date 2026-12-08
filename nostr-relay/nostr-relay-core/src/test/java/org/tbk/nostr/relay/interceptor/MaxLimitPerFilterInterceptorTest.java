package org.tbk.nostr.relay.interceptor;

import org.junit.jupiter.api.Test;
import org.tbk.nostr.proto.*;
import org.tbk.nostr.relay.NostrRequestContext;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class MaxLimitPerFilterInterceptorTest {

    private final List<Response> responses = new ArrayList<>();

    private final MaxLimitPerFilterInterceptor sut = new MaxLimitPerFilterInterceptor(100);

    private NostrRequestContext context() {
        NostrRequestContext context = mock(NostrRequestContext.class);
        when(context.add(any())).thenAnswer(invocation -> responses.add(invocation.getArgument(0)));
        return context;
    }

    private static Filter filterWithLimit(int limit) {
        return Filter.newBuilder().setLimit(limit).build();
    }

    private static Request req(Filter... filters) {
        return Request.newBuilder()
                .setReq(ReqRequest.newBuilder()
                        .setId("sub0")
                        .addAllFilters(Arrays.asList(filters))
                        .build())
                .build();
    }

    @Test
    void itShouldAllowReqWithoutFilters() {
        assertThat(sut.preHandle(context(), req()), is(true));
        assertThat(responses, is(empty()));
    }

    @Test
    void itShouldAllowFilterWithoutLimit() {
        assertThat(sut.preHandle(context(), req(Filter.newBuilder().build())), is(true));
        assertThat(responses, is(empty()));
    }

    @Test
    void itShouldAllowLimitExactlyAtMaximum() {
        assertThat(sut.preHandle(context(), req(filterWithLimit(99), filterWithLimit(100))), is(true));
        assertThat(responses, is(empty()));
    }

    @Test
    void itShouldRejectLimitAboveMaximum() {
        assertThat(sut.preHandle(context(), req(filterWithLimit(101))), is(false));

        assertThat(responses, hasSize(1));
        assertThat(responses.getFirst().getKindCase(), is(Response.KindCase.CLOSED));
        ClosedResponse closed = responses.getFirst().getClosed();
        assertThat(closed.getSubscriptionId(), is("sub0"));
        assertThat(closed.getMessage(), is("error: Maximum limit per filter in REQ message. Maximum is 100, got 101"));
    }

    @Test
    void itShouldRejectIfAnyFilterExceedsMaximumAndReportOnlyTheFirstOffendingFilter() {
        assertThat(sut.preHandle(context(), req(filterWithLimit(1), filterWithLimit(200), filterWithLimit(300))), is(false));

        assertThat(responses, hasSize(1));
        assertThat(responses.getFirst().getClosed().getMessage(), org.hamcrest.Matchers.endsWith("got 200"));
    }

    @Test
    void itShouldIgnoreNonReqRequests() {
        NostrRequestContext context = mock(NostrRequestContext.class);
        Request count = Request.newBuilder()
                .setCount(CountRequest.newBuilder()
                        .setId("sub0")
                        .addFilters(filterWithLimit(1_000))
                        .build())
                .build();

        assertThat(sut.preHandle(context, count), is(true));
        verifyNoInteractions(context);
    }
}
