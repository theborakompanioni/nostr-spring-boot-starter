package org.tbk.nostr.relay.interceptor;

import org.junit.jupiter.api.Test;
import org.tbk.nostr.proto.*;
import org.tbk.nostr.relay.NostrRequestContext;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class MaxFilterCountInterceptorTest {

    private final List<Response> responses = new ArrayList<>();

    private NostrRequestContext context() {
        NostrRequestContext context = mock(NostrRequestContext.class);
        when(context.add(any())).thenAnswer(invocation -> responses.add(invocation.getArgument(0)));
        return context;
    }

    private static Request req(int filterCount) {
        return Request.newBuilder()
                .setReq(ReqRequest.newBuilder()
                        .setId("sub0")
                        .addAllFilters(IntStream.range(0, filterCount)
                                .mapToObj(i -> Filter.newBuilder().setKinds(KindList.newBuilder().addValues(i)).build())
                                .toList())
                        .build())
                .build();
    }

    @Test
    void itShouldAllowReqWithoutFilters() {
        MaxFilterCountInterceptor sut = new MaxFilterCountInterceptor(2);

        assertThat(sut.preHandle(context(), req(0)), is(true));
        assertThat(responses, is(empty()));
    }

    @Test
    void itShouldAllowReqBelowLimit() {
        MaxFilterCountInterceptor sut = new MaxFilterCountInterceptor(2);

        assertThat(sut.preHandle(context(), req(1)), is(true));
        assertThat(responses, is(empty()));
    }

    @Test
    void itShouldAllowReqExactlyAtLimit() {
        MaxFilterCountInterceptor sut = new MaxFilterCountInterceptor(2);

        assertThat(sut.preHandle(context(), req(2)), is(true));
        assertThat(responses, is(empty()));
    }

    @Test
    void itShouldRejectReqAboveLimitWithClosedResponse() {
        MaxFilterCountInterceptor sut = new MaxFilterCountInterceptor(2);

        assertThat(sut.preHandle(context(), req(3)), is(false));

        assertThat(responses, hasSize(1));
        assertThat(responses.getFirst().getKindCase(), is(Response.KindCase.CLOSED));
        ClosedResponse closed = responses.getFirst().getClosed();
        assertThat(closed.getSubscriptionId(), is("sub0"));
        assertThat(closed.getMessage(), is("error: Maximum filter in REQ message. Maximum is 2, got 3"));
    }

    @Test
    void itShouldRejectAnyFilterIfLimitIsZero() {
        MaxFilterCountInterceptor sut = new MaxFilterCountInterceptor(0);

        assertThat(sut.preHandle(context(), req(0)), is(true));
        assertThat(sut.preHandle(context(), req(1)), is(false));
        assertThat(responses, hasSize(1));
    }

    @Test
    void itShouldIgnoreNonReqRequests() {
        MaxFilterCountInterceptor sut = new MaxFilterCountInterceptor(0);
        NostrRequestContext context = mock(NostrRequestContext.class);

        Request close = Request.newBuilder()
                .setClose(CloseRequest.newBuilder().setId("sub0").build())
                .build();
        Request count = Request.newBuilder()
                .setCount(CountRequest.newBuilder()
                        .setId("sub0")
                        .addFilters(Filter.newBuilder().build())
                        .addFilters(Filter.newBuilder().build())
                        .build())
                .build();

        assertThat(sut.preHandle(context, close), is(true));
        assertThat(sut.preHandle(context, count), is(true));
        verifyNoInteractions(context);
    }
}
