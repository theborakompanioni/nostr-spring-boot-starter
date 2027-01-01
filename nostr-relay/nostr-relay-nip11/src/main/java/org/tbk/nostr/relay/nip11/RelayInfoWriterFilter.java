package org.tbk.nostr.relay.nip11;

import jakarta.servlet.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.tbk.nostr.nip11.RelayInfoDocument;
import org.tbk.nostr.relay.utils.MoreHttpRequests;
import org.tbk.nostr.relay.utils.RequestPathMatcher;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Set;

import static java.util.Objects.requireNonNull;


public class RelayInfoWriterFilter implements Filter {
    private static final MediaType APPLICATION_JSON_NOSTR = new MediaType("application", "nostr+json");

    private static final Set<String> READ_METHODS = Set.of(HttpMethod.GET.name(), HttpMethod.HEAD.name());

    private final RequestPathMatcher path;

    private final String json;

    private final int contentLength;

    public RelayInfoWriterFilter(String path, RelayInfoDocument relayInfoDocument) {
        this.path = new RequestPathMatcher(path);
        this.json = requireNonNull(relayInfoDocument).toJson();
        this.contentLength = this.json.getBytes(StandardCharsets.UTF_8).length;
    }

    @Override
    public void doFilter(ServletRequest servletRequest, ServletResponse servletResponse, FilterChain filterChain) throws IOException, ServletException {
        if (servletRequest instanceof HttpServletRequest httpServletRequest
            && servletResponse instanceof HttpServletResponse httpServletResponse) {
            if (isRelayInfoDocumentRequest(httpServletRequest)) {
                writeCorsHeaders(httpServletResponse);
                writeRelayInfoDocument(httpServletResponse);
                return;
            }
            if (isRelayInfoDocumentPreflightRequest(httpServletRequest)) {
                writeCorsHeaders(httpServletResponse);
                httpServletResponse.setStatus(HttpServletResponse.SC_NO_CONTENT);
                return;
            }
        }

        filterChain.doFilter(servletRequest, servletResponse);
    }

    private void writeRelayInfoDocument(HttpServletResponse response) throws IOException {
        response.setContentType(APPLICATION_JSON_NOSTR.toString());
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentLength(contentLength);
        response.getWriter().write(json);
    }

    /**
     * NIP-11: "Relays MUST accept CORS requests by sending Access-Control-Allow-Origin, Access-Control-Allow-Headers,
     * and Access-Control-Allow-Methods headers".
     */
    private static void writeCorsHeaders(HttpServletResponse response) {
        response.setHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "*");
        response.setHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS, "*");
        response.setHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS, "GET, HEAD, OPTIONS");
    }

    private boolean isRelayInfoDocumentPreflightRequest(HttpServletRequest request) {
        return HttpMethod.OPTIONS.name().equalsIgnoreCase(request.getMethod())
               // others are for the application, e.g. a form at the same path
               && READ_METHODS.contains(request.getHeader(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD))
               && path.matches(request);
    }

    private static boolean acceptsRelayInfoDocument(String acceptHeaderValue) {
        try {
            return MediaType.parseMediaTypes(acceptHeaderValue).stream()
                    .anyMatch(it -> APPLICATION_JSON_NOSTR.equalsTypeAndSubtype(it));
        } catch (Exception e) {
            return false;
        }
    }

    private boolean isRelayInfoDocumentRequest(HttpServletRequest request) {
        boolean isGetRequest = HttpMethod.GET.name().equalsIgnoreCase(request.getMethod())
                               || HttpMethod.HEAD.name().equalsIgnoreCase(request.getMethod());
        if (!isGetRequest) {
            return false;
        }
        if (MoreHttpRequests.isWebSocketHandshakeRequest(request)) {
            return false;
        }
        boolean isWebsocketPath = path.matches(request);
        if (!isWebsocketPath) {
            return false;
        }
        boolean hasExpectedHeader = MoreHttpRequests.headerMatches(request, HttpHeaders.ACCEPT, RelayInfoWriterFilter::acceptsRelayInfoDocument);
        if (!hasExpectedHeader) {
            return false;
        }

        return true;
    }
}
