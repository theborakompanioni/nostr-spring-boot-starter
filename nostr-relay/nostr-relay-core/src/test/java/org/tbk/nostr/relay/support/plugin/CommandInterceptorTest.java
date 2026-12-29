package org.tbk.nostr.relay.support.plugin;

import org.junit.jupiter.api.Test;
import org.tbk.nostr.proto.Request;
import org.tbk.nostr.relay.plugin.CommandHandler;
import org.tbk.nostr.relay.plugin.PublishRequest;
import org.tbk.nostr.relay.plugin.Reply;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.fail;
import static org.tbk.nostr.relay.support.plugin.PluginTestContext.*;

class CommandInterceptorTest {

    private static final int JOIN = 28934;

    private static final int LEAVE = 28936;

    private final PluginTestContext client = new PluginTestContext();

    private static CommandHandler handler(Set<Integer> kinds, Function<PublishRequest, Reply> handle) {
        return new CommandHandler() {
            @Override
            public Set<Integer> kinds() {
                return kinds;
            }

            @Override
            public Reply handle(PublishRequest request) {
                return handle.apply(request);
            }
        };
    }

    @Test
    void itShouldAnswerWithTheReply() {
        CommandInterceptor sut = new CommandInterceptor(List.of(
                handler(Set.of(JOIN), request -> Reply.ok("info: welcome!")),
                handler(Set.of(LEAVE), request -> Reply.refused("restricted: not a member."))));
        Request join = event(JOIN);
        Request leave = event(LEAVE);

        sut.preHandle(client.context, join);
        sut.preHandle(client.context, leave);

        assertThat(client.responses, contains(
                ok(join, true, "info: welcome!"),
                ok(leave, false, "restricted: not a member.")));
    }

    // commands are neither stored nor passed on
    @Test
    void itShouldEndTheChain() {
        List<PublishRequest> requests = new ArrayList<>();
        CommandInterceptor sut = new CommandInterceptor(List.of(handler(Set.of(JOIN), request -> {
            requests.add(request);
            return Reply.ok("");
        })));
        Request join = event(JOIN);

        assertThat(sut.preHandle(client.context, join), is(false));
        assertThat(requests.stream().map(PublishRequest::event).toList(), contains(join.getEvent().getEvent()));
    }

    @Test
    void itShouldPassOtherEvents() {
        CommandInterceptor sut = new CommandInterceptor(List.of(
                // the kind of an event that is not set
                handler(Set.of(0, JOIN), request -> fail("must not be called"))));

        assertThat(sut.preHandle(client.context, event(1)), is(true));
        assertThat(sut.preHandle(client.context, req("sub")), is(true));
        assertThat(client.responses, is(empty()));
    }

    @Test
    void itShouldRefuseTwoHandlersOfOneKind() {
        List<CommandHandler> handlers = List.of(
                handler(Set.of(JOIN), request -> Reply.ok("")),
                handler(Set.of(LEAVE, JOIN), request -> Reply.ok("")));

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> new CommandInterceptor(handlers));
        assertThat(e.getMessage(), containsString("28934"));
    }
}
