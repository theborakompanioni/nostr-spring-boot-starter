package org.tbk.nostr.relay.interceptor;

import com.google.protobuf.ByteString;
import org.junit.jupiter.api.Test;
import org.tbk.nostr.proto.*;
import org.tbk.nostr.relay.NostrRequestContext;

import java.util.ArrayList;
import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RefusalsTest {
    private static final String MESSAGE = "blocked: No.";
    private static final Event EVENT = Event.newBuilder().setId(ByteString.copyFrom(new byte[]{1, 2, 3})).build();

    private final List<Response> responses = new ArrayList<>();

    private Response refuse(Request request) {
        NostrRequestContext context = mock(NostrRequestContext.class);
        when(context.add(any())).thenAnswer(invocation -> responses.add(invocation.getArgument(0)));

        assertThat(Refusals.refuse(context, request, MESSAGE), is(false));
        assertThat(responses, hasSize(1));
        return responses.getFirst();
    }

    private static void assertRefusedWithOk(Response response) {
        assertThat(response.getKindCase(), is(Response.KindCase.OK));
        assertThat(response.getOk().getEventId(), is(EVENT.getId()));
        assertThat(response.getOk().getSuccess(), is(false));
        assertThat(response.getOk().getMessage(), is(MESSAGE));
    }

    private static void assertRefusedWithClosed(Response response) {
        assertThat(response.getKindCase(), is(Response.KindCase.CLOSED));
        assertThat(response.getClosed().getSubscriptionId(), is("sub0"));
        assertThat(response.getClosed().getMessage(), is(MESSAGE));
    }

    @Test
    void itShouldRefuseEventWithOk() {
        assertRefusedWithOk(refuse(Request.newBuilder().setEvent(EventRequest.newBuilder().setEvent(EVENT)).build()));
    }

    @Test
    void itShouldRefuseAuthWithOk() {
        assertRefusedWithOk(refuse(Request.newBuilder().setAuth(AuthRequest.newBuilder().setEvent(EVENT)).build()));
    }

    @Test
    void itShouldRefuseReqWithClosed() {
        assertRefusedWithClosed(refuse(Request.newBuilder().setReq(ReqRequest.newBuilder().setId("sub0")).build()));
    }

    @Test
    void itShouldRefuseCountWithClosed() {
        assertRefusedWithClosed(refuse(Request.newBuilder().setCount(CountRequest.newBuilder().setId("sub0")).build()));
    }

    @Test
    void itShouldRefuseUnknownWithNotice() {
        Response response = refuse(Request.getDefaultInstance());
        assertThat(response.getKindCase(), is(Response.KindCase.NOTICE));
        assertThat(response.getNotice().getMessage(), is(MESSAGE));
    }

    // NIP-01 defines no answer to CLOSE
    @Test
    void itShouldNotRefuseClose() {
        NostrRequestContext context = mock(NostrRequestContext.class);
        Request close = Request.newBuilder().setClose(CloseRequest.newBuilder().setId("sub0")).build();
        assertThrows(IllegalArgumentException.class, () -> Refusals.refuse(context, close, MESSAGE));
    }
}
