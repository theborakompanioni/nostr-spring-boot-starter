package org.tbk.nostr.relay.plugin.ratelimit;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.util.Arrays;
import java.util.HexFormat;

/**
 * The key of an address: IPv6 is cut to its 64-bit prefix, which a single subscriber usually holds.
 */
final class IpKeys {

    private IpKeys() {
    }

    static String keyOf(InetAddress address) {
        if (address instanceof Inet6Address) {
            // no colon: cannot collide with the text of an IPv4 address
            return HexFormat.of().formatHex(Arrays.copyOf(address.getAddress(), 8));
        }
        return address.getHostAddress();
    }
}
