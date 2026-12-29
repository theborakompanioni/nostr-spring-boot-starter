package org.tbk.nostr.relay.support.plugin;

import lombok.extern.slf4j.Slf4j;
import org.tbk.nostr.proto.Request;
import org.tbk.nostr.relay.NostrRequestContext;
import org.tbk.nostr.relay.handler.ParseErrorHandler;
import org.tbk.nostr.relay.interceptor.AuthenticationChallenger;
import org.tbk.nostr.relay.interceptor.Refusals;
import org.tbk.nostr.relay.interceptor.RequestHandlerInterceptor;
import org.tbk.nostr.relay.plugin.Client;
import org.tbk.nostr.relay.plugin.Decision;
import org.tbk.nostr.relay.plugin.MessagePolicy;
import org.tbk.nostr.relay.plugin.MessageRequest;
import org.tbk.nostr.relay.plugin.MessageType;
import org.tbk.nostr.relay.request.InvalidRequestException;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Optional;

/**
 * Refuses messages that a policy refuses: as interceptor those that can be read, all others with
 * {@link #guard(ParseErrorHandler)}.
 */
@Slf4j
public class MessagePolicies implements RequestHandlerInterceptor {

    private record ContextMessageRequest(MessageType type, Client client) implements MessageRequest {
    }

    private final List<MessagePolicy> policies;

    private final PluginRefusals refusals;

    /**
     * @param challenger asks clients to log in, or {@code null} if they cannot
     */
    public MessagePolicies(List<MessagePolicy> policies, @Nullable AuthenticationChallenger challenger) {
        this.policies = List.copyOf(policies);
        this.refusals = new PluginRefusals(challenger);
    }

    @Override
    public boolean preHandle(NostrRequestContext context, Request request) {
        MessageType type = switch (request.getKindCase()) {
            case EVENT -> MessageType.EVENT;
            case REQ -> MessageType.REQ;
            case COUNT -> MessageType.COUNT;
            case CLOSE -> MessageType.CLOSE;
            case AUTH -> MessageType.AUTH;
            case UNKNOWN, KIND_NOT_SET -> MessageType.UNKNOWN;
        };
        if (type == MessageType.CLOSE) {
            askAboutClose(context);
            return true;
        }
        return findRefusal(context, type)
                .map(it -> refusals.refuse(context, request, it))
                .orElse(true);
    }

    // it counts, but is never refused: it is not answered, and frees resources
    private void askAboutClose(NostrRequestContext context) {
        try {
            findRefusal(context, MessageType.CLOSE);
        } catch (RuntimeException e) {
            log.debug("Ignored a failed policy for a CLOSE message.");
        }
    }

    /**
     * Asks the policies before the given handler answers a message that cannot be read. The handler also answers
     * refused messages: it is passed the refusal instead of the original error.
     */
    public ParseErrorHandler guard(ParseErrorHandler delegate) {
        return (context, message, error) ->
                delegate.handleParseError(context, message, findUnreadableRefusal(context)
                        .<Exception>map(it -> withMessage(it, error))
                        .orElse(error));
    }

    // exceptions must not be thrown while handling errors: the connection would be closed
    private Optional<String> findUnreadableRefusal(NostrRequestContext context) {
        try {
            return findRefusal(context, MessageType.INVALID).map(it -> refusals.message(context, it));
        } catch (RuntimeException e) {
            log.warn("Unhandled error while handling an unreadable message: {}", e.getMessage());
            return Optional.of(Refusals.INTERNAL_ERROR);
        }
    }

    private static InvalidRequestException withMessage(String message, Exception error) {
        return error instanceof InvalidRequestException e
                ? new InvalidRequestException(message, e.getType().orElse(null), e.getSubscriptionId().orElse(null), e.getEventId().orElse(null), e)
                : new InvalidRequestException(message, null, null, error);
    }

    private Optional<Decision> findRefusal(NostrRequestContext context, MessageType type) {
        ContextMessageRequest request = new ContextMessageRequest(type, new ContextClient(context));
        for (MessagePolicy policy : policies) {
            Decision decision = PluginCalls.call(policy, () -> policy.check(request));
            if (!decision.isAccepted()) {
                log.debug("{} refused {} message: {}", policy.getClass().getName(), type, decision.message());
                return Optional.of(decision);
            }
        }
        return Optional.empty();
    }
}
