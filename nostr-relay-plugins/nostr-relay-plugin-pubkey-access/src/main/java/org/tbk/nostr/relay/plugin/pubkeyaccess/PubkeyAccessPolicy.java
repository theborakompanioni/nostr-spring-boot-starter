package org.tbk.nostr.relay.plugin.pubkeyaccess;

import fr.acinq.bitcoin.XonlyPublicKey;
import lombok.RequiredArgsConstructor;
import org.springframework.core.annotation.Order;
import org.tbk.nostr.relay.plugin.Decision;
import org.tbk.nostr.relay.plugin.PubkeyAccess;
import org.tbk.nostr.relay.plugin.PublishPolicy;
import org.tbk.nostr.relay.plugin.PublishRequest;

/**
 * Refuses events of banned authors and, if restricted, of all that are not allowed.
 */
@Order(100)
@RequiredArgsConstructor
public class PubkeyAccessPolicy implements PublishPolicy {

    private final PubkeyAccess access;

    private final boolean restricted;

    @Override
    public Decision check(PublishRequest request) {
        XonlyPublicKey author = request.author();
        if (access.isBanned(author)) {
            return Decision.blocked("pubkey is banned.");
        }
        if (restricted && !access.isAllowed(author)) {
            return Decision.notAllowed("pubkey is not allowed.");
        }
        return Decision.accept();
    }
}
