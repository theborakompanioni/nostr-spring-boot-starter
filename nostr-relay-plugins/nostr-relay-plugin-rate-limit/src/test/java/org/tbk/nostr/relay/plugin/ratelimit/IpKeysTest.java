package org.tbk.nostr.relay.plugin.ratelimit;

import org.junit.jupiter.api.Test;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;

class IpKeysTest {

    private static String key(String address) throws UnknownHostException {
        return IpKeys.keyOf(InetAddress.getByName(address));
    }

    @Test
    void itShouldUseIpv4AsIs() throws UnknownHostException {
        assertThat(key("192.0.2.1"), is("192.0.2.1"));
    }

    @Test
    void itShouldCutIpv6To64Bits() throws UnknownHostException {
        assertThat(key("2001:db8::1"), is(key("2001:db8::ffff:ffff:ffff:ffff")));
        assertThat(key("2001:db8:0:1::1"), is(not(key("2001:db8::1"))));
    }

    @Test
    void itShouldIgnoreTheScope() throws UnknownHostException {
        byte[] bytes = InetAddress.getByName("fe80::1").getAddress();

        assertThat(IpKeys.keyOf(Inet6Address.getByAddress(null, bytes, 3)), is(key("fe80::1")));
    }

    @Test
    void itShouldTreatMappedIpv4AsIpv4() throws UnknownHostException {
        assertThat(key("::ffff:192.0.2.1"), is("192.0.2.1"));
    }
}
