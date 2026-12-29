package org.tbk.nostr.relay.plugin.allowlist.interceptor;

import com.google.protobuf.ByteString;
import fr.acinq.bitcoin.XonlyPublicKey;
import org.junit.jupiter.api.Test;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.proto.*;
import org.tbk.nostr.relay.NostrRequestContext;
import org.tbk.nostr.relay.interceptor.AccessControlExemption;
import org.tbk.nostr.relay.plugin.allowlist.StaticAllowlist;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AllowlistInterceptorTest {
    private static final XonlyPublicKey LISTED = SimpleSigner.random().getPublicKey();
    private static final XonlyPublicKey OTHER = SimpleSigner.random().getPublicKey();

    private final List<Response> responses = new ArrayList<>();

    private boolean handle(Request request, AccessControlExemption... exemptions) {
        NostrRequestContext context = mock(NostrRequestContext.class);
        when(context.add(any())).thenAnswer(invocation -> responses.add(invocation.getArgument(0)));
        return new AllowlistInterceptor(new StaticAllowlist(List.of(LISTED)), List.of(exemptions)).preHandle(context, request);
    }

    private static Event event(XonlyPublicKey author) {
        return Event.newBuilder()
                .setId(ByteString.copyFrom(new byte[]{1, 2, 3}))
                .setPubkey(ByteString.copyFrom(author.value.toByteArray()))
                .setKind(1)
                .build();
    }

    private static Request publish(XonlyPublicKey author) {
        return Request.newBuilder().setEvent(EventRequest.newBuilder().setEvent(event(author))).build();
    }

    @Test
    void itShouldAcceptListedAuthor() {
        assertThat(handle(publish(LISTED)), is(true));
        assertThat(responses, is(empty()));
    }

    @Test
    void itShouldRefuseAuthorNotOnTheList() {
        assertThat(handle(publish(OTHER), event -> false), is(false));
        assertThat(responses, hasSize(1));
        OkResponse ok = responses.getFirst().getOk();
        assertThat(ok.getEventId(), is(event(OTHER).getId()));
        assertThat(ok.getSuccess(), is(false));
        assertThat(ok.getMessage(), is("blocked: pubkey is not allowed."));
    }

    @Test
    void itShouldAcceptExemptEvent() {
        assertThat(handle(publish(OTHER), event -> false, event -> event.equals(event(OTHER))), is(true));
        assertThat(responses, is(empty()));
    }

    @Test
    void itShouldNotAskForExemptionsOfListedAuthors() {
        AtomicInteger asked = new AtomicInteger();
        assertThat(handle(publish(LISTED), event -> asked.incrementAndGet() > 0), is(true));
        assertThat(asked.get(), is(0));
    }

    @Test
    void itShouldIgnoreOtherRequests() {
        assertThat(handle(Request.newBuilder().setAuth(AuthRequest.newBuilder().setEvent(event(OTHER))).build()), is(true));
        assertThat(handle(Request.newBuilder().setReq(ReqRequest.newBuilder().setId("sub0")).build()), is(true));
        assertThat(handle(Request.newBuilder().setCount(CountRequest.newBuilder().setId("sub0")).build()), is(true));
        assertThat(handle(Request.newBuilder().setClose(CloseRequest.newBuilder().setId("sub0")).build()), is(true));
        assertThat(responses, is(empty()));
    }
}
