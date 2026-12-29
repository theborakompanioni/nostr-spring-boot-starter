package org.tbk.nostr.relay.support.plugin;

import fr.acinq.bitcoin.XonlyPublicKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.proto.*;
import org.tbk.nostr.relay.interceptor.AccessControlExemption;
import org.tbk.nostr.relay.interceptor.AuthenticationChallenger;
import org.tbk.nostr.relay.plugin.Decision;
import org.tbk.nostr.relay.plugin.PublishPolicy;
import org.tbk.nostr.relay.plugin.PublishRequest;
import org.tbk.nostr.util.MorePublicKeys;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.fail;
import static org.tbk.nostr.relay.support.plugin.PluginTestContext.*;

class PublishPolicyInterceptorTest {

    private static final int NOTE = 1;

    private static final int VANISH = 62;

    private static final int COMMAND = 28934;

    private static final AccessControlExemption VANISH_IS_EXEMPT = event -> event.getKind() == VANISH;

    private static final Response CHALLENGE = Response.newBuilder()
            .setAuth(AuthResponse.newBuilder().setChallenge("challenge"))
            .build();

    private static final AuthenticationChallenger CHALLENGER = context -> context.add(CHALLENGE);

    private final PluginTestContext client = new PluginTestContext();

    private static PublishPolicyInterceptor interceptor(PublishPolicy... policies) {
        return new PublishPolicyInterceptor(List.of(policies), List.of(VANISH_IS_EXEMPT), Set.of(COMMAND), CHALLENGER);
    }

    @Test
    void itShouldAcceptIfAllPoliciesAccept() {
        PublishPolicy accept = request -> Decision.accept();

        assertThat(interceptor(accept, accept).preHandle(client.context, event(NOTE)), is(true));
        assertThat(client.responses, is(empty()));
    }

    @Test
    void itShouldAnswerWithTheFirstRefusal() {
        Request event = event(NOTE);
        PublishPolicyInterceptor sut = interceptor(
                request -> Decision.blocked("first."),
                request -> fail("must not be asked"));

        assertThat(sut.preHandle(client.context, event), is(false));
        assertThat(client.responses, contains(ok(event, false, "blocked: first.")));
    }

    @Test
    void itShouldIgnoreOtherRequests() {
        PublishPolicyInterceptor sut = interceptor(request -> fail("must not be asked"));
        Request auth = Request.newBuilder()
                .setAuth(AuthRequest.newBuilder().setEvent(event(22242).getEvent().getEvent()))
                .build();

        assertThat(sut.preHandle(client.context, req("sub")), is(true));
        assertThat(sut.preHandle(client.context, auth), is(true));
        assertThat(client.responses, is(empty()));
    }

    @ParameterizedTest
    @CsvSource({
            "NOT_ALLOWED,   1,     false",
            "NOT_ALLOWED,   28934, true",
            "NOT_ALLOWED,   62,    true",
            "AUTH_REQUIRED, 1,     false",
            "AUTH_REQUIRED, 28934, true",
            "AUTH_REQUIRED, 62,    true",
            "BLOCKED,       1,     false",
            "BLOCKED,       28934, false",
            "BLOCKED,       62,    true",
            "RATE_LIMITED,  1,     false",
            "RATE_LIMITED,  28934, false",
            "RATE_LIMITED,  62,    false",
    })
    void itShouldApplyTheExemptions(Decision.Reason reason, int kind, boolean accepted) {
        Decision refusal = switch (reason) {
            case NOT_ALLOWED -> Decision.notAllowed("no.");
            case BLOCKED -> Decision.blocked("no.");
            case RATE_LIMITED -> Decision.rateLimited("no.");
            case AUTH_REQUIRED -> Decision.authRequired("no.");
        };

        assertThat(interceptor(request -> refusal).preHandle(client.context, event(kind)), is(accepted));
        assertThat(client.responses, accepted ? is(empty()) : is(not(empty())));
    }

    @Test
    void itShouldGoOnWithTheNextPolicyAfterAnIgnoredRefusal() {
        Request vanish = event(VANISH);
        PublishPolicyInterceptor sut = interceptor(
                request -> Decision.notAllowed("not on the list."),
                request -> Decision.rateLimited("slow down."));

        assertThat(sut.preHandle(client.context, vanish), is(false));
        assertThat(client.responses, contains(ok(vanish, false, "rate-limited: slow down.")));
    }

    // exemptions might query the store
    @Test
    void itShouldNotAskForExemptionsOfAcceptedEvents() {
        PublishPolicyInterceptor sut = new PublishPolicyInterceptor(List.of(request -> Decision.accept()),
                List.of(event -> fail("must not be asked")), Set.of(), null);

        assertThat(sut.preHandle(client.context, event(VANISH)), is(true));
    }

    @Test
    void itShouldChallengeIfAuthenticationIsRequired() {
        Request event = event(NOTE);

        assertThat(interceptor(request -> Decision.authRequired("log in.")).preHandle(client.context, event), is(false));
        assertThat(client.responses, contains(CHALLENGE, ok(event, false, "auth-required: log in.")));
    }

    @Test
    void itShouldAnswerRestrictedIfLoggedIn() {
        client.login(SimpleSigner.random().getPublicKey());
        Request event = event(NOTE);

        assertThat(interceptor(request -> Decision.authRequired("members only.")).preHandle(client.context, event), is(false));
        assertThat(client.responses, contains(ok(event, false, "restricted: members only.")));
    }

    @Test
    void itShouldAnswerBlockedWithoutNip42() {
        Request event = event(NOTE);
        PublishPolicyInterceptor sut = new PublishPolicyInterceptor(
                List.of(request -> Decision.authRequired("members only.")), List.of(), Set.of(), null);

        assertThat(sut.preHandle(client.context, event), is(false));
        assertThat(client.responses, contains(ok(event, false, "blocked: members only.")));
    }

    @Test
    void itShouldPassTheClient() throws Exception {
        List<PublishRequest> requests = new ArrayList<>();
        PublishPolicyInterceptor sut = interceptor(request -> {
            requests.add(request);
            return Decision.accept();
        });
        InetAddress address = InetAddress.getByName("203.0.113.7");
        XonlyPublicKey key = SimpleSigner.random().getPublicKey();
        Request event = event(NOTE);

        sut.preHandle(client.context, event);
        sut.preHandle(new PluginTestContext().address(new InetSocketAddress(address, 1234)).login(key).context, event);

        assertThat(requests.getFirst().event(), is(event.getEvent().getEvent()));
        assertThat(requests.getFirst().author(), is(MorePublicKeys.fromEvent(event.getEvent().getEvent())));
        assertThat(requests.getFirst().client().address(), is(Optional.empty()));
        assertThat(requests.getFirst().client().authenticatedKeys(), is(empty()));
        assertThat(requests.getLast().client().address(), is(Optional.of(address)));
        assertThat(requests.getLast().client().authenticatedKeys(), contains(key));
    }
}
