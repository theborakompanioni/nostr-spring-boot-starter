package org.tbk.nostr.relay.interceptor;

import org.junit.jupiter.api.Test;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.Request;
import org.tbk.nostr.relay.NostrEventReceived;
import org.tbk.nostr.relay.NostrRequestContext;
import org.tbk.nostr.util.MoreEvents;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.is;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class EventReceivedInterceptorTest {
    private static final Event EVENT = MoreEvents.createFinalizedTextNote(SimpleSigner.random(), "GM");

    private static NostrRequestContext context(Event handled) {
        NostrRequestContext context = mock(NostrRequestContext.class);
        when(context.getHandledEvent()).thenReturn(Optional.ofNullable(handled));
        return context;
    }

    @Test
    void itShouldTellTheApplicationAboutHandledEvents() {
        List<Object> published = new ArrayList<>();
        EventReceivedInterceptor sut = new EventReceivedInterceptor(published::add);

        sut.postHandle(context(null), Request.getDefaultInstance());
        assertThat(published, is(empty()));

        sut.postHandle(context(EVENT), Request.getDefaultInstance());
        assertThat(published, contains(new NostrEventReceived(EVENT)));
    }

    @Test
    void itShouldNotFailWithTheApplication() {
        new EventReceivedInterceptor(event -> {
            throw new IllegalStateException("listener failed");
        }).postHandle(context(EVENT), Request.getDefaultInstance());
    }
}
