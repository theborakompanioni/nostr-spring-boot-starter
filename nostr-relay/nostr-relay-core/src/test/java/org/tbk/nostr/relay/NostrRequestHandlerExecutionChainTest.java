package org.tbk.nostr.relay;

import org.junit.jupiter.api.Test;
import org.tbk.nostr.proto.Request;
import org.tbk.nostr.relay.interceptor.RequestHandlerInterceptor;

import java.util.ArrayList;
import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;

class NostrRequestHandlerExecutionChainTest {

    private static RequestHandlerInterceptor postHandle(List<String> invoked, String name, RuntimeException error) {
        return new RequestHandlerInterceptor() {
            @Override
            public void postHandle(NostrRequestContext context, Request request) {
                invoked.add(name);
                if (error != null) {
                    throw error;
                }
            }
        };
    }

    // the request has already been handled: e.g. an event stored and acknowledged must still be passed on to
    // subscribers (by an interceptor invoked last), even if a cleanup of another interceptor fails
    @Test
    void itShouldInvokeAllPostHandleMethodsEvenIfOneFails() {
        List<String> invoked = new ArrayList<>();
        IllegalStateException first = new IllegalStateException("first");
        IllegalStateException second = new IllegalStateException("second");

        NostrRequestHandlerExecutionChain sut = new NostrRequestHandlerExecutionChain(List.of(
                postHandle(invoked, "a", null),
                postHandle(invoked, "b", second),
                postHandle(invoked, "c", first)
        ));

        Exception e = assertThrows(Exception.class, () -> sut.applyPostHandle(mock(NostrRequestContext.class), Request.getDefaultInstance()));

        assertThat(invoked, contains("c", "b", "a"));
        assertThat(e, is(sameInstance(first)));
        assertThat(e.getSuppressed(), arrayContaining(sameInstance(second)));
    }
}
