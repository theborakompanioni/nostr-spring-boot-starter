package org.tbk.nostr.relay;

import org.tbk.nostr.proto.Request;
import org.tbk.nostr.relay.interceptor.RequestHandlerInterceptor;

import java.util.Collections;
import java.util.List;

import static java.util.Objects.requireNonNull;

/**
 * Handler execution chain, consisting of handler object and any handler interceptors.
 */
public class NostrRequestHandlerExecutionChain {

    private final List<RequestHandlerInterceptor> interceptors;

    public NostrRequestHandlerExecutionChain(List<RequestHandlerInterceptor> interceptors) {
        this.interceptors = Collections.unmodifiableList(requireNonNull(interceptors));
    }

    /**
     * Apply preHandle methods of registered interceptors.
     *
     * @return {@code true} if the execution chain should proceed with the
     * next interceptor or the handler itself. Else, it is assumed
     * that this interceptor has already dealt with the response itself.
     */
    boolean applyPreHandle(NostrRequestContext context, Request request) throws Exception {
        for (RequestHandlerInterceptor interceptor : this.interceptors) {
            if (!interceptor.preHandle(context, request)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Apply postHandle methods of registered interceptors.
     */
    void applyHandle(NostrRequestContext context, Request request, NostrWebSocketHandler handler) throws Exception {
        switch (request.getKindCase()) {
            case EVENT -> handler.handleEventMessage(context, request.getEvent());
            case REQ -> handler.handleReqMessage(context, request.getReq());
            case CLOSE -> handler.handleCloseMessage(context, request.getClose());
            case COUNT -> handler.handleCountMessage(context, request.getCount());
            case AUTH -> handler.handleAuthMessage(context, request.getAuth());
            case UNKNOWN, KIND_NOT_SET -> handler.handleUnknownMessage(context, request);
        }
    }

    /**
     * Apply postHandle methods of registered interceptors (in reverse order).
     *
     * <p>All of them are invoked, even if one of them fails, as the request has already been handled (e.g. an event
     * stored and acknowledged, that must still be passed on to subscribers). The first exception is rethrown after all
     * of them have been invoked (any further exceptions are added as suppressed).
     */
    void applyPostHandle(NostrRequestContext context, Request request) throws Exception {
        Exception error = null;
        for (int i = this.interceptors.size() - 1; i >= 0; i--) {
            RequestHandlerInterceptor interceptor = this.interceptors.get(i);
            try {
                interceptor.postHandle(context, request);
            } catch (Exception e) {
                if (error == null) {
                    error = e;
                } else {
                    error.addSuppressed(e);
                }
            }
        }
        if (error != null) {
            throw error;
        }
    }
}
