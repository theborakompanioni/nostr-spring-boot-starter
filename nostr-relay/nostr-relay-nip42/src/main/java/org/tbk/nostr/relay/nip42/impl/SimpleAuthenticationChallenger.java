package org.tbk.nostr.relay.nip42.impl;

import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import org.tbk.nostr.proto.AuthResponse;
import org.tbk.nostr.proto.Response;
import org.tbk.nostr.relay.NostrRequestContext;
import org.tbk.nostr.relay.interceptor.AuthenticationChallenger;
import org.tbk.nostr.relay.nip42.Nip42Support;

/**
 * Repeats the challenge of the session, or creates one if there is none.
 */
@RequiredArgsConstructor
public class SimpleAuthenticationChallenger implements AuthenticationChallenger {

    @NonNull
    private final Nip42Support nip42Support;

    @Override
    public void challenge(NostrRequestContext context) {
        String challenge = context.getAuthenticationChallenge()
                .orElseGet(() -> nip42Support.createNewChallenge(context.getSession()));
        context.setAuthenticationChallenge(challenge);

        context.add(Response.newBuilder()
                .setAuth(AuthResponse.newBuilder()
                        .setChallenge(challenge)
                        .build())
                .build());
    }
}
