package org.tbk.nostr.relay.support.plugin;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.web.socket.TextMessage;
import org.tbk.nostr.proto.CloseRequest;
import org.tbk.nostr.proto.Request;
import org.tbk.nostr.relay.handler.DefaultParseErrorHandler;
import org.tbk.nostr.relay.plugin.*;

import java.util.List;
import java.util.Set;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.tbk.nostr.relay.support.plugin.PluginTestContext.event;

/**
 * Failures of plugins are logged with the class of the plugin and a stack trace.
 */
@ExtendWith(OutputCaptureExtension.class)
class PluginFailureTest {

    private static class FailingPlugin implements PublishPolicy, MessagePolicy, CommandHandler {
        @Override
        public Decision check(PublishRequest request) {
            throw new IllegalStateException("on purpose");
        }

        @Override
        public Decision check(MessageRequest request) {
            throw new IllegalStateException("on purpose");
        }

        @Override
        public Set<Integer> kinds() {
            return Set.of(1);
        }

        @Override
        public Reply handle(PublishRequest request) {
            throw new IllegalStateException("on purpose");
        }
    }

    private final PluginTestContext client = new PluginTestContext();

    private final FailingPlugin plugin = new FailingPlugin();

    private static void assertLogged(CapturedOutput output) {
        assertThat(output.getAll(), containsString("Plugin failed: " + FailingPlugin.class.getName()));
        assertThat(output.getAll(), containsString("at " + FailingPlugin.class.getName()));
    }

    @Test
    void itShouldLogPublishPolicies(CapturedOutput output) {
        PublishPolicyInterceptor sut = new PublishPolicyInterceptor(List.of(plugin), List.of(), Set.of(), null);

        assertThrows(IllegalStateException.class, () -> sut.preHandle(client.context, event(1)));
        assertLogged(output);
    }

    @Test
    void itShouldLogCommandHandlers(CapturedOutput output) {
        CommandInterceptor sut = new CommandInterceptor(List.of(plugin));

        assertThrows(IllegalStateException.class, () -> sut.preHandle(client.context, event(1)));
        assertLogged(output);
    }

    @Test
    void itShouldLogMessagePolicies(CapturedOutput output) {
        MessagePolicies sut = new MessagePolicies(List.of(plugin), null);

        assertThrows(IllegalStateException.class, () -> sut.preHandle(client.context, event(1)));
        assertLogged(output);
    }

    @Test
    void itShouldLogMessagePoliciesOnClose(CapturedOutput output) {
        new MessagePolicies(List.of(plugin), null).preHandle(client.context,
                Request.newBuilder().setClose(CloseRequest.newBuilder().setId("sub")).build());
        assertLogged(output);
    }

    @Test
    void itShouldLogMessagePoliciesOnUnreadableMessages(CapturedOutput output) throws Exception {
        new MessagePolicies(List.of(plugin), null).guard(new DefaultParseErrorHandler())
                .handleParseError(client.context, new TextMessage("not json"), new IllegalArgumentException("not json"));
        assertLogged(output);
    }

    @Test
    void itShouldLogPluginsWithoutAnAnswer(CapturedOutput output) {
        PublishPolicy policy = request -> null;
        PublishPolicyInterceptor sut = new PublishPolicyInterceptor(List.of(policy), List.of(), Set.of(), null);

        assertThrows(NullPointerException.class, () -> sut.preHandle(client.context, event(1)));
        assertThat(output.getAll(), containsString("Plugin failed: " + policy.getClass().getName()));
    }
}
