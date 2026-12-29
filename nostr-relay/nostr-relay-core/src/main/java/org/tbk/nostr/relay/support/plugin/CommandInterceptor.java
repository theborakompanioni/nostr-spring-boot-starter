package org.tbk.nostr.relay.support.plugin;

import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.OkResponse;
import org.tbk.nostr.proto.Request;
import org.tbk.nostr.proto.Response;
import org.tbk.nostr.relay.NostrRequestContext;
import org.tbk.nostr.relay.interceptor.RequestHandlerInterceptor;
import org.tbk.nostr.relay.plugin.CommandHandler;
import org.tbk.nostr.relay.plugin.Reply;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Passes commands to their handler. The chain ends here: they are neither stored nor passed on to subscribers.
 */
public class CommandInterceptor implements RequestHandlerInterceptor {

    private final Map<Integer, CommandHandler> handlers;

    /**
     * @throws IllegalStateException if there is more than one handler for a kind
     */
    public CommandInterceptor(List<CommandHandler> handlers) {
        Map<Integer, CommandHandler> handlerByKind = new HashMap<>();
        for (CommandHandler handler : handlers) {
            for (Integer kind : handler.kinds()) {
                CommandHandler other = handlerByKind.putIfAbsent(kind, handler);
                if (other != null) {
                    throw new IllegalStateException("More than one plugin handles commands of kind %d: %s and %s"
                            .formatted(kind, other.getClass().getName(), handler.getClass().getName()));
                }
            }
        }
        this.handlers = Map.copyOf(handlerByKind);
    }

    public Set<Integer> kinds() {
        return handlers.keySet();
    }

    @Override
    public boolean preHandle(NostrRequestContext context, Request request) {
        if (request.getKindCase() != Request.KindCase.EVENT) {
            return true;
        }

        Event event = request.getEvent().getEvent();
        CommandHandler handler = handlers.get(event.getKind());
        if (handler == null) {
            return true;
        }

        Reply reply = PluginCalls.call(handler, () -> handler.handle(ContextPublishRequest.of(context, event)));
        context.add(Response.newBuilder()
                .setOk(OkResponse.newBuilder()
                        .setEventId(event.getId())
                        .setSuccess(reply.isOk())
                        .setMessage(reply.message())
                        .build())
                .build());
        return false;
    }
}
