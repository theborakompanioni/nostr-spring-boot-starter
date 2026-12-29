package org.tbk.nostr.relay.nip62.interceptor;

import org.junit.jupiter.api.Test;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.Request;
import org.tbk.nostr.relay.NostrRequestContext;

import java.util.Optional;

import static org.mockito.Mockito.*;

class VanishRequestInterceptorTest {

    private final VanishRequestInterceptor sut = new VanishRequestInterceptor();

    private static NostrRequestContext handled(Event event) {
        NostrRequestContext context = mock(NostrRequestContext.class);
        when(context.getHandledEvent()).thenReturn(Optional.ofNullable(event));
        return context;
    }

    @Test
    void itShouldNotPassOnRequestsToVanish() {
        NostrRequestContext context = handled(Event.newBuilder().setKind(62).build());

        sut.postHandle(context, Request.getDefaultInstance());

        verify(context).clearHandledEvent();
    }

    @Test
    void itShouldPassOnOtherEvents() {
        NostrRequestContext note = handled(Event.newBuilder().setKind(1).build());
        NostrRequestContext none = handled(null);

        sut.postHandle(note, Request.getDefaultInstance());
        sut.postHandle(none, Request.getDefaultInstance());

        verify(note, never()).clearHandledEvent();
        verify(none, never()).clearHandledEvent();
    }
}
