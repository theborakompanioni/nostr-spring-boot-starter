package org.tbk.nostr.relay.config;

import org.junit.jupiter.api.Test;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.socket.WebSocketHandler;
import org.tbk.nostr.relay.support.plugin.ClientAddress;

import java.net.InetSocketAddress;
import java.util.HashMap;
import java.util.Map;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.mockito.Mockito.mock;

class ClientAddressInterceptorTest {

    @Test
    void itShouldStoreTheAddressOfTheRequest() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("192.0.2.1");
        request.setRemotePort(50000);
        Map<String, Object> attributes = new HashMap<>();

        boolean proceed = new ClientAddressInterceptor().beforeHandshake(new ServletServerHttpRequest(request),
                mock(ServerHttpResponse.class), mock(WebSocketHandler.class), attributes);

        assertThat(proceed, is(true));
        assertThat(attributes, is(Map.of(ClientAddress.SESSION_ATTRIBUTE, new InetSocketAddress("192.0.2.1", 50000))));
    }
}
