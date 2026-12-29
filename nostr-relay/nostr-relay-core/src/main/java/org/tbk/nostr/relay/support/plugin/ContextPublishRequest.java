package org.tbk.nostr.relay.support.plugin;

import fr.acinq.bitcoin.XonlyPublicKey;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.relay.NostrRequestContext;
import org.tbk.nostr.relay.plugin.Client;
import org.tbk.nostr.relay.plugin.PublishRequest;
import org.tbk.nostr.util.MorePublicKeys;

record ContextPublishRequest(Event event, XonlyPublicKey author, Client client) implements PublishRequest {

    static ContextPublishRequest of(NostrRequestContext context, Event event) {
        return new ContextPublishRequest(event, MorePublicKeys.fromEvent(event), new ContextClient(context));
    }
}
