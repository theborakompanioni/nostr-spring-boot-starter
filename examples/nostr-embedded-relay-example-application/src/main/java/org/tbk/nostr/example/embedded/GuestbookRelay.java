package org.tbk.nostr.example.embedded;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import org.tbk.nostr.base.Kinds;
import org.tbk.nostr.identity.Signer;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.proto.OkResponse;
import org.tbk.nostr.relay.NostrEventReceived;
import org.tbk.nostr.relay.NostrRelayPublisher;
import org.tbk.nostr.util.MoreEvents;

/**
 * Connects the guestbook with the relay.
 */
@Component
class GuestbookRelay {
    private static final Logger log = LoggerFactory.getLogger(GuestbookRelay.class);

    // a real application would keep its key
    private final Signer signer = SimpleSigner.random();
    private final Guestbook guestbook;
    // none if the relay is switched off
    private final ObjectProvider<NostrRelayPublisher> relay;

    GuestbookRelay(Guestbook guestbook, ObjectProvider<NostrRelayPublisher> relay) {
        this.guestbook = guestbook;
        this.relay = relay;
    }

    /**
     * Tells the subscribers of the relay. After the commit: events are in another database here.
     */
    @TransactionalEventListener
    void publish(Guestbook.Signed signed) {
        relay.ifAvailable(it -> {
            OkResponse ok = it.publish(MoreEvents.createFinalizedTextNote(signer, signed.message()));
            if (!ok.getSuccess()) {
                log.warn("The relay refused a message of the guestbook: {}", ok.getMessage());
            }
        });
    }

    /**
     * Notes of nostr clients sign the guestbook, too.
     */
    @EventListener
    void receive(NostrEventReceived received) {
        if (received.event().getKind() == Kinds.kindTextNote.getValue()) {
            guestbook.add(received.event().getContent());
        }
    }
}
