package org.tbk.nostr.relay.support.plugin;

import fr.acinq.bitcoin.XonlyPublicKey;
import org.tbk.nostr.identity.Signer;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.nips.Nip1;
import org.tbk.nostr.proto.*;
import org.tbk.nostr.relay.NostrRequestContext;
import org.tbk.nostr.relay.NostrWebSocketSession;
import org.tbk.nostr.util.MoreEvents;

import java.net.InetSocketAddress;
import java.security.Principal;
import java.util.ArrayList;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * A request context that records its responses.
 */
final class PluginTestContext {

    final NostrRequestContext context = mock(NostrRequestContext.class);

    final NostrWebSocketSession session = mock(NostrWebSocketSession.class);

    final List<Response> responses = new ArrayList<>();

    private final List<Principal> authentications = new ArrayList<>();

    PluginTestContext() {
        when(context.getSession()).thenReturn(session);
        when(context.getAuthentications()).thenReturn(authentications);
        when(context.isAuthenticated()).thenCallRealMethod();
        doAnswer(invocation -> responses.add(invocation.getArgument(0))).when(context).add(any());
    }

    PluginTestContext address(InetSocketAddress address) {
        when(session.getRemoteAddress()).thenReturn(address);
        return this;
    }

    PluginTestContext login(XonlyPublicKey key) {
        return login(key.value.toHex());
    }

    PluginTestContext login(String name) {
        authentications.add(() -> name);
        return this;
    }

    static Request event(int kind) {
        Signer signer = SimpleSigner.random();
        return event(MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM").setKind(kind)));
    }

    static Request event(Event event) {
        return Request.newBuilder().setEvent(EventRequest.newBuilder().setEvent(event)).build();
    }

    static Request req(String id) {
        return Request.newBuilder().setReq(ReqRequest.newBuilder().setId(id).addFilters(Filter.newBuilder())).build();
    }

    static Response ok(Request request, boolean success, String message) {
        return Response.newBuilder().setOk(OkResponse.newBuilder()
                .setEventId(request.getEvent().getEvent().getId())
                .setSuccess(success)
                .setMessage(message)).build();
    }
}
