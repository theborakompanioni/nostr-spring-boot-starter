package org.tbk.nostr.relay.nip42.interceptor;

import org.tbk.nostr.proto.Request;
import org.tbk.nostr.relay.NostrRequestContext;
import org.tbk.nostr.relay.interceptor.AuthenticationChallenger;
import org.tbk.nostr.relay.interceptor.Refusals;
import org.tbk.nostr.relay.nip42.Nip42Support;
import org.tbk.nostr.relay.nip42.impl.SimpleAuthenticationChallenger;

import static java.util.Objects.requireNonNull;

public class SimpleAuthenticationInterceptor implements AuthenticationInterceptor {

    private final Nip42Support nip42Support;

    private final AuthenticationChallenger challenger;

    public SimpleAuthenticationInterceptor(Nip42Support nip42Support) {
        this.nip42Support = requireNonNull(nip42Support);
        this.challenger = new SimpleAuthenticationChallenger(nip42Support);
    }

    @Override
    public boolean preHandleUnauthenticated(NostrRequestContext context, Request request) {
        if (Boolean.FALSE.equals(nip42Support.requiresAuthentication(context, request).block())) {
            return true;
        }

        // the challenge first: clients can authenticate right away when they receive the refusal
        challenger.challenge(context);
        return Refusals.refuse(context, request, "auth-required: authentication required.");
    }
}
