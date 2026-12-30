package org.tbk.nostr.relay.plugin.ratelimit;

import fr.acinq.bitcoin.XonlyPublicKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.relay.plugin.Client;
import org.tbk.nostr.relay.plugin.Decision;
import org.tbk.nostr.relay.plugin.MessageRequest;
import org.tbk.nostr.relay.plugin.MessageType;

import javax.annotation.Nullable;
import java.net.InetAddress;
import java.util.Optional;
import java.util.Set;
import java.util.stream.IntStream;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
class RateLimitPolicyTest {

    private static final Decision ACCEPTED = Decision.accept();

    private static final Decision TOO_MANY_EVENTS = Decision.rateLimited("too many events, slow down.");

    private static final Decision TOO_MANY_REQUESTS = Decision.rateLimited("too many requests, slow down.");

    private final RateLimitPolicy policy = policy(true);

    private static RateLimitPolicy policy(boolean perPubkey) {
        return new RateLimitPolicy(
                new RateLimit("events-per-ip", 1, 2),
                new RateLimit("requests-per-ip", 1, 2),
                perPubkey ? new RateLimit("events-per-pubkey", 1, 2) : null,
                () -> 0L);
    }

    private static InetAddress ip(String address) {
        try {
            return InetAddress.getByName(address);
        } catch (Exception e) {
            throw new IllegalArgumentException(e);
        }
    }

    private static InetAddress ip(int n) {
        return ip("192.0.2." + n);
    }

    private static XonlyPublicKey key() {
        return SimpleSigner.random().getPublicKey();
    }

    private static MessageRequest request(MessageType type, @Nullable InetAddress address, XonlyPublicKey... pubkeys) {
        return request(type, false, address, pubkeys);
    }

    private static MessageRequest request(MessageType type, boolean trusted, @Nullable InetAddress address, XonlyPublicKey... pubkeys) {
        Client client = mock(Client.class);
        when(client.isTrusted()).thenReturn(trusted);
        when(client.address()).thenReturn(Optional.ofNullable(address));
        when(client.authenticatedKeys()).thenReturn(Set.of(pubkeys));
        MessageRequest request = mock(MessageRequest.class);
        when(request.type()).thenReturn(type);
        when(request.client()).thenReturn(client);
        return request;
    }

    private static MessageRequest event(@Nullable InetAddress address, XonlyPublicKey... pubkeys) {
        return request(MessageType.EVENT, address, pubkeys);
    }

    @Test
    void itShouldLimitEventsPerIp() {
        InetAddress address = ip(1);

        assertThat(policy.check(event(address)), is(ACCEPTED));
        assertThat(policy.check(event(address)), is(ACCEPTED));
        assertThat(policy.check(event(address)), is(TOO_MANY_EVENTS));
        assertThat(policy.check(event(ip(2))), is(ACCEPTED));
    }

    @Test
    void itShouldCountRequestsTogether() {
        InetAddress address = ip(1);

        assertThat(policy.check(request(MessageType.REQ, address)), is(ACCEPTED));
        assertThat(policy.check(request(MessageType.COUNT, address)), is(ACCEPTED));
        assertThat(policy.check(request(MessageType.AUTH, address)), is(TOO_MANY_REQUESTS));
    }

    @Test
    void itShouldCountEventsAndRequestsSeparately() {
        InetAddress address = ip(1);
        policy.check(event(address));
        policy.check(event(address));

        assertThat(policy.check(event(address)), is(TOO_MANY_EVENTS));
        assertThat(policy.check(request(MessageType.REQ, address)), is(ACCEPTED));
    }

    @ParameterizedTest
    @EnumSource(value = MessageType.class, names = {"CLOSE", "UNKNOWN", "INVALID"})
    void itShouldNotCountOtherTypes(MessageType type) {
        InetAddress address = ip(1);

        IntStream.range(0, 10).forEach(i -> assertThat(policy.check(request(type, address)), is(ACCEPTED)));
        assertThat(policy.check(event(address)), is(ACCEPTED));
        assertThat(policy.check(request(MessageType.REQ, address)), is(ACCEPTED));
    }

    @Test
    void itShouldLimitTheIpOfLoggedInClients() {
        InetAddress address = ip(1);

        assertThat(policy.check(event(address, key())), is(ACCEPTED));
        assertThat(policy.check(event(address, key())), is(ACCEPTED));
        assertThat(policy.check(event(address, key())), is(TOO_MANY_EVENTS));
    }

    @Test
    void itShouldLimitEventsPerPubkey() {
        XonlyPublicKey pubkey = key();

        assertThat(policy.check(event(ip(1), pubkey)), is(ACCEPTED));
        assertThat(policy.check(event(ip(2), pubkey)), is(ACCEPTED));
        assertThat(policy.check(event(ip(3), pubkey)), is(TOO_MANY_EVENTS));
    }

    @Test
    void itShouldIgnorePubkeysUnlessSet() {
        RateLimitPolicy withoutPubkeys = policy(false);
        XonlyPublicKey pubkey = key();

        IntStream.range(1, 11).forEach(i -> assertThat(withoutPubkeys.check(event(ip(i), pubkey)), is(ACCEPTED)));
    }

    @Test
    void itShouldChargeAllPubkeys() {
        XonlyPublicKey a = key();
        XonlyPublicKey b = key();
        policy.check(event(ip(1), a));
        policy.check(event(ip(2), a));

        assertThat(policy.check(event(ip(3), a, b)), is(TOO_MANY_EVENTS));
        assertThat(policy.check(event(ip(4), a, b)), is(TOO_MANY_EVENTS));
        assertThat(policy.check(event(ip(5), b)), is(TOO_MANY_EVENTS));
    }

    @Test
    void itShouldNotChargePubkeysIfTheIpIsRefused() {
        XonlyPublicKey a = key();
        InetAddress address = ip(1);
        policy.check(event(address));
        policy.check(event(address));

        assertThat(policy.check(event(address, a)), is(TOO_MANY_EVENTS));
        assertThat(policy.check(event(address, a)), is(TOO_MANY_EVENTS));
        assertThat(policy.check(event(ip(2), a)), is(ACCEPTED));
    }

    @ParameterizedTest
    @ValueSource(strings = {"127.0.0.1", "::1"})
    void itShouldLimitLocalhost(String address) {
        InetAddress localhost = ip(address);

        assertThat(policy.check(event(localhost)), is(ACCEPTED));
        assertThat(policy.check(event(localhost)), is(ACCEPTED));
        assertThat(policy.check(event(localhost)), is(TOO_MANY_EVENTS));
    }

    @Test
    void itShouldWarnOnceWhenLocalhostIsRefused(CapturedOutput output) {
        InetAddress localhost = ip("127.0.0.1");

        policy.check(event(localhost));
        policy.check(event(localhost));
        assertThat(output.getAll(), not(containsString("trusted-port")));

        policy.check(event(localhost));
        policy.check(event(localhost));
        policy.check(request(MessageType.REQ, localhost));
        assertThat(output.getAll().lines().filter(it -> it.contains("trusted-port")).count(), is(1L));
        assertThat(output.getAll(), containsString("WARN"));
    }

    @Test
    void itShouldWarnIfTheRequestLimitOfLocalhostIsUsedUp(CapturedOutput output) {
        InetAddress localhost = ip("127.0.0.1");

        policy.check(request(MessageType.REQ, localhost));
        policy.check(request(MessageType.REQ, localhost));
        assertThat(output.getAll(), not(containsString("trusted-port")));

        assertThat(policy.check(request(MessageType.REQ, localhost)), is(TOO_MANY_REQUESTS));
        assertThat(output.getAll(), containsString("trusted-port"));
    }

    @Test
    void itShouldNotLimitTrustedClients() {
        InetAddress localhost = ip("127.0.0.1");
        XonlyPublicKey pubkey = key();

        IntStream.range(0, 10).forEach(i -> {
            assertThat(policy.check(request(MessageType.EVENT, true, localhost, pubkey)), is(ACCEPTED));
            assertThat(policy.check(request(MessageType.REQ, true, localhost, pubkey)), is(ACCEPTED));
            assertThat(policy.check(request(MessageType.AUTH, true, localhost, pubkey)), is(ACCEPTED));
        });
        // nothing was counted
        assertThat(policy.check(event(localhost)), is(ACCEPTED));
        assertThat(policy.check(request(MessageType.REQ, localhost)), is(ACCEPTED));
        // the pubkey keeps its whole burst
        assertThat(policy.check(event(ip(1), pubkey)), is(ACCEPTED));
        assertThat(policy.check(event(ip(2), pubkey)), is(ACCEPTED));
        assertThat(policy.check(event(ip(3), pubkey)), is(TOO_MANY_EVENTS));
    }

    @Test
    void itShouldShareOneLimitWithoutAnAddress() {
        assertThat(policy.check(event(null, key())), is(ACCEPTED));
        assertThat(policy.check(event(null, key())), is(ACCEPTED));
        assertThat(policy.check(event(null, key())), is(TOO_MANY_EVENTS));
        assertThat(policy.check(event(ip(1))), is(ACCEPTED));

        assertThat(policy.check(request(MessageType.REQ, null)), is(ACCEPTED));
        assertThat(policy.check(request(MessageType.REQ, null)), is(ACCEPTED));
        assertThat(policy.check(request(MessageType.REQ, null)), is(TOO_MANY_REQUESTS));
        assertThat(policy.check(request(MessageType.REQ, ip(1))), is(ACCEPTED));
    }

    @ParameterizedTest
    @EnumSource(value = MessageType.class, names = {"EVENT", "REQ", "COUNT", "AUTH"})
    void itShouldWarnOnceAboutClientsWithoutAnAddress(MessageType type, CapturedOutput output) {
        policy.check(request(type, ip(1)));
        policy.check(request(MessageType.CLOSE, null));
        assertThat(output.getAll(), not(containsString("WARN")));

        XonlyPublicKey pubkey = key();
        policy.check(request(type, null, pubkey));
        policy.check(request(type, null, pubkey));
        policy.check(event(null));
        policy.check(request(MessageType.REQ, null));
        assertThat(output.getAll().lines().filter(it -> it.contains("WARN") && it.contains("without an address")).count(), is(1L));
        assertThat(output.getAll(), not(containsString(pubkey.value.toHex())));
    }
}
