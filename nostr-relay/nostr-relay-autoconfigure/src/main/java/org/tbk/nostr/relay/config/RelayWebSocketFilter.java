package org.tbk.nostr.relay.config;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.FilterConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.util.function.SingletonSupplier;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.springframework.web.socket.server.support.WebSocketHttpRequestHandler;
import org.springframework.web.util.WebUtils;
import org.tbk.nostr.relay.utils.MoreHttpRequests;
import org.tbk.nostr.relay.utils.RequestPathMatcher;

import java.io.IOException;
import java.util.List;
import java.util.function.Supplier;

/**
 * Connects websocket clients to the relay. All other requests are left to the application, also those at the same path.
 */
final class RelayWebSocketFilter implements Filter {
    private final RequestPathMatcher path;
    private final SingletonSupplier<WebSocketHttpRequestHandler> handler;
    private FilterConfig config;

    /**
     * @param handler asked for with the first client
     */
    RelayWebSocketFilter(String path, Supplier<WebSocketHandler> handler, List<HandshakeInterceptor> interceptors) {
        this.path = new RequestPathMatcher(path);
        this.handler = SingletonSupplier.of(() -> {
            WebSocketHttpRequestHandler requestHandler = new WebSocketHttpRequestHandler(handler.get());
            requestHandler.setHandshakeInterceptors(interceptors);
            if (config != null) {
                requestHandler.setServletContext(config.getServletContext());
            }
            requestHandler.start();
            return requestHandler;
        });
    }

    @Override
    public void init(FilterConfig filterConfig) {
        this.config = filterConfig;
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain) throws IOException, ServletException {
        if (request instanceof HttpServletRequest httpRequest && response instanceof HttpServletResponse httpResponse
            && MoreHttpRequests.isWebSocketHandshakeRequest(httpRequest) && path.matches(httpRequest)) {
            if (hasValidOrigin(httpRequest)) {
                handler.obtain().handleRequest(httpRequest, httpResponse);
            } else {
                httpResponse.setStatus(HttpServletResponse.SC_BAD_REQUEST);
            }
        } else {
            chain.doFilter(request, response);
        }
    }

    // the handler would throw: anyone could fill the log with stack traces
    private static boolean hasValidOrigin(HttpServletRequest request) {
        try {
            WebUtils.isSameOrigin(new ServletServerHttpRequest(request));
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
