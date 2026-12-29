package org.tbk.nostr.relay.interceptor;

import lombok.RequiredArgsConstructor;
import org.tbk.nostr.proto.Request;
import org.tbk.nostr.relay.NostrRequestContext;

@RequiredArgsConstructor
public class MaxFilterCountInterceptor implements RequestHandlerInterceptor {

    private final int maxFilterCount;

    @Override
    public boolean preHandle(NostrRequestContext context, Request request) {
        if (request.getKindCase() == Request.KindCase.REQ) {
            return handleReqMessage(context, request);
        }

        return true;
    }

    private boolean handleReqMessage(NostrRequestContext context, Request request) {
        int filtersCount = request.getReq().getFiltersCount();
        if (filtersCount <= maxFilterCount) {
            return true;
        }

        return Refusals.refuse(context, request,
                "error: Maximum filter in REQ message. Maximum is %d, got %d".formatted(maxFilterCount, filtersCount));
    }
}
