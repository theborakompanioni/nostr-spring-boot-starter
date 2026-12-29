package org.tbk.nostr.relay.support.plugin;

import fr.acinq.bitcoin.XonlyPublicKey;
import org.tbk.nostr.relay.NostrRequestContext;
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
        return Optional.ofNullable(context.getSession().getRemoteAddress()).map(InetSocketAddress::getAddress);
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
