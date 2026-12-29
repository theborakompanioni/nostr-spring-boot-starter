package org.tbk.nostr.relay.plugin;

import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DecisionTest {

    @Test
    void itShouldPrefixTheMessage() {
        assertThat(Decision.notAllowed("x").message(), is("blocked: x"));
        assertThat(Decision.blocked("x").message(), is("blocked: x"));
        assertThat(Decision.rateLimited("x").message(), is("rate-limited: x"));
        assertThat(Decision.authRequired("x").message(), is("auth-required: x"));
    }

    @Test
    void itShouldAcceptWithoutReason() {
        Decision accepted = Decision.accept();

        assertThat(accepted.isAccepted(), is(true));
        assertThat(accepted.reason(), is(Optional.empty()));
        assertThat(accepted.message(), is(""));
    }

    @Test
    void itShouldCompareByReasonAndMessage() {
        assertThat(Decision.blocked("x"), is(Decision.blocked("x")));
        assertThat(Decision.blocked("x").hashCode(), is(Decision.blocked("x").hashCode()));
        assertThat(Decision.blocked("x"), is(not(Decision.blocked("y"))));
        // the same message, but not the same reason
        assertThat(Decision.blocked("x"), is(not(Decision.notAllowed("x"))));
    }

    @Test
    void itShouldRequireAMessage() {
        assertThrows(NullPointerException.class, () -> Decision.blocked(null));
    }
}
