package org.tbk.nostr.relay.support.plugin;

import fr.acinq.bitcoin.XonlyPublicKey;
import org.tbk.nostr.relay.NostrRequestContext;
import org.tbk.nostr.relay.NostrWebSocketSession;
import org.tbk.nostr.relay.plugin.Client;
import org.tbk.nostr.util.MorePublicKeys;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.security.Principal;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

record ContextClient(NostrRequestContext context) implements Client {

    @Override
    public Optional<InetAddress> address() {
        NostrWebSocketSession session = context.getSession();
        InetSocketAddress address = session.getAttributes().get(ClientAddress.SESSION_ATTRIBUTE) instanceof InetSocketAddress it
                ? it
                : session.getRemoteAddress();
        return Optional.ofNullable(address).map(InetSocketAddress::getAddress);
    }

    @Override
    public boolean isTrusted() {
        return Boolean.TRUE.equals(context.getSession().getAttributes().get(TrustedPort.SESSION_ATTRIBUTE));
    }

    @Override
    public Set<XonlyPublicKey> authenticatedKeys() {
        return context.getAuthentications().stream()
                .map(Principal::getName)
                // names are up to the application
                .filter(MorePublicKeys::isValidPublicKeyString)
                .map(MorePublicKeys::fromHex)
                .collect(Collectors.toUnmodifiableSet());
    }
}
