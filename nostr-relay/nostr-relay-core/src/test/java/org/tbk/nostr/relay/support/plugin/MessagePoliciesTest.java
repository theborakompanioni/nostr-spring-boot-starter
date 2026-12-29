package org.tbk.nostr.relay.support.plugin;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.web.socket.TextMessage;
import org.tbk.nostr.proto.*;
import org.tbk.nostr.relay.handler.DefaultParseErrorHandler;
import org.tbk.nostr.relay.handler.ParseErrorHandler;
import org.tbk.nostr.relay.plugin.Decision;
import org.tbk.nostr.relay.plugin.MessagePolicy;
import org.tbk.nostr.relay.plugin.MessageType;
import org.tbk.nostr.relay.request.InvalidRequestException;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.Mockito.*;
import static org.tbk.nostr.relay.support.plugin.PluginTestContext.*;

class MessagePoliciesTest {

    private static final TextMessage MESSAGE = new TextMessage("[]");

    private static final Request CLOSE = Request.newBuilder().setClose(CloseRequest.newBuilder().setId("sub")).build();

    private final PluginTestContext client = new PluginTestContext();

    private final List<MessageType> asked = new ArrayList<>();

    private MessagePolicies answering(Decision decision) {
        return policies(request -> {
            asked.add(request.type());
            return decision;
        });
    }

    private static MessagePolicies policies(MessagePolicy... policies) {
        return new MessagePolicies(List.of(policies), null);
    }

    private static Response closed(String id, String message) {
        return Response.newBuilder()
                .setClosed(ClosedResponse.newBuilder().setSubscriptionId(id).setMessage(message))
                .build();
    }

    private static Response notice(String message) {
        return Response.newBuilder().setNotice(NoticeResponse.newBuilder().setMessage(message)).build();
    }

    private static Stream<Arguments> itShouldAskForEveryType() {
        return Stream.of(
                arguments(event(1), MessageType.EVENT),
                arguments(req("sub"), MessageType.REQ),
                arguments(Request.newBuilder().setCount(CountRequest.newBuilder().setId("sub")).build(), MessageType.COUNT),
                arguments(CLOSE, MessageType.CLOSE),
                arguments(Request.newBuilder().setAuth(AuthRequest.getDefaultInstance()).build(), MessageType.AUTH),
                arguments(Request.newBuilder().setUnknown(UnknownMessage.getDefaultInstance()).build(), MessageType.UNKNOWN),
                arguments(Request.getDefaultInstance(), MessageType.UNKNOWN)
        );
    }

    @ParameterizedTest
    @MethodSource
    void itShouldAskForEveryType(Request request, MessageType type) {
        assertThat(answering(Decision.accept()).preHandle(client.context, request), is(true));
        assertThat(asked, contains(type));
        assertThat(client.responses, is(empty()));
    }

    @Test
    void itShouldRefuseWithTheRequiredResponse() {
        MessagePolicies sut = answering(Decision.rateLimited("slow down."));
        Request event = event(1);

        assertThat(sut.preHandle(client.context, event), is(false));
        assertThat(sut.preHandle(client.context, req("sub")), is(false));
        assertThat(client.responses, contains(
                ok(event, false, "rate-limited: slow down."),
                closed("sub", "rate-limited: slow down.")));
    }

    @Test
    void itShouldNeverRefuseClose() {
        assertThat(answering(Decision.rateLimited("slow down.")).preHandle(client.context, CLOSE), is(true));
        assertThat(asked, contains(MessageType.CLOSE));
        assertThat(client.responses, is(empty()));
    }

    @Test
    void itShouldPassCloseIfAPolicyFails() {
        MessagePolicies sut = policies(request -> {
            throw new IllegalStateException("on purpose");
        });

        assertThat(sut.preHandle(client.context, CLOSE), is(true));
        assertThat(client.responses, is(empty()));
    }

    @Test
    void itShouldRefuseUnreadableRequestsWithClosed() throws Exception {
        answering(Decision.rateLimited("slow down.")).guard(new DefaultParseErrorHandler())
                .handleParseError(client.context, MESSAGE, new InvalidRequestException("invalid: filter", "REQ", "sub"));

        assertThat(asked, contains(MessageType.INVALID));
        assertThat(client.responses, contains(closed("sub", "rate-limited: slow down.")));
    }

    @Test
    void itShouldRefuseUnreadableMessagesWithNotice() throws Exception {
        answering(Decision.rateLimited("slow down.")).guard(new DefaultParseErrorHandler())
                .handleParseError(client.context, MESSAGE, new IllegalArgumentException("not json"));

        assertThat(client.responses, contains(notice("rate-limited: slow down.")));
    }

    // exceptions of the error handler close the connection
    @Test
    void itShouldAnswerIfAPolicyFailsOnAnUnreadableMessage() throws Exception {
        MessagePolicies sut = policies(request -> {
            throw new IllegalStateException("on purpose");
        });

        sut.guard(new DefaultParseErrorHandler())
                .handleParseError(client.context, MESSAGE, new IllegalArgumentException("not json"));

        assertThat(client.responses, contains(notice("error: Internal error.")));
    }

    @Test
    void itShouldDelegateIfAccepted() throws Exception {
        ParseErrorHandler delegate = mock(ParseErrorHandler.class);
        Exception error = new IllegalArgumentException("not json");

        answering(Decision.accept()).guard(delegate).handleParseError(client.context, MESSAGE, error);

        verify(delegate).handleParseError(client.context, MESSAGE, error);
        assertThat(client.responses, is(empty()));
    }
}
