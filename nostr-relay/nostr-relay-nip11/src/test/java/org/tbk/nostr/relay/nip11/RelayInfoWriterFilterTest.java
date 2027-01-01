package org.tbk.nostr.relay.nip11;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.tbk.nostr.nip11.RelayInfoDocument;

import static org.assertj.core.api.Assertions.assertThat;

class RelayInfoWriterFilterTest {
    private final RelayInfoWriterFilter sut = new RelayInfoWriterFilter("/relay",
            RelayInfoDocument.newBuilder().name("test").build());

    private MockHttpServletResponse answer(MockHttpServletRequest request) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        sut.doFilter(request, response, chain);
        return chain.getRequest() == null ? response : null;
    }

    private static MockHttpServletRequest get(String uri) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
        request.addHeader("Accept", "application/nostr+json");
        return request;
    }

    private static MockHttpServletRequest preflight(String method) {
        MockHttpServletRequest request = new MockHttpServletRequest("OPTIONS", "/relay");
        request.addHeader("Access-Control-Request-Method", method);
        return request;
    }

    @Test
    void itShouldDescribeTheRelay() throws Exception {
        assertThat(answer(get("/relay")).getContentAsString()).contains("\"name\":\"test\"");
    }

    @Test
    void itShouldLeaveOtherRequestsToTheApplication() throws Exception {
        assertThat(answer(get("/"))).isNull();
        assertThat(answer(get("/relay/"))).isNull();
        assertThat(answer(new MockHttpServletRequest("GET", "/relay"))).isNull();
        MockHttpServletRequest handshake = get("/relay");
        handshake.addHeader("Upgrade", "websocket");
        assertThat(answer(handshake)).isNull();
    }

    @Test
    void itShouldAnswerPreflightRequestsForReadingOnly() throws Exception {
        assertThat(answer(preflight("GET")).getStatus()).isEqualTo(204);
        assertThat(answer(preflight("POST"))).isNull();
    }
}
