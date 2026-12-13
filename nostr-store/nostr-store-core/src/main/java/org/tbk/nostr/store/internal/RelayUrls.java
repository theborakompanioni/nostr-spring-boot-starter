package org.tbk.nostr.store.internal;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

/**
 * Normalises relay urls, so that one relay is stored once.
 */
public final class RelayUrls {

    private RelayUrls() {
        throw new UnsupportedOperationException();
    }

    /**
     * Lowercases scheme and host, removes default ports, fragments and a trailing slash.
     *
     * @throws IllegalArgumentException if the url is not a websocket url
     */
    public static String normalize(String url) {
        URI uri;
        try {
            uri = new URI(url.trim());
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("Invalid relay url", e);
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if ((!"ws".equals(scheme) && !"wss".equals(scheme)) || uri.getHost() == null) {
            throw new IllegalArgumentException("Invalid relay url");
        }
        int port = uri.getPort();
        boolean defaultPort = port < 0 || ("ws".equals(scheme) && port == 80) || ("wss".equals(scheme) && port == 443);
        String path = uri.getRawPath() == null ? "" : uri.getRawPath();
        while (path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        return scheme + "://" + uri.getHost().toLowerCase(Locale.ROOT)
               + (defaultPort ? "" : ":" + port)
               + path
               + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery());
    }
}
