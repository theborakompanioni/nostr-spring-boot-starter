package org.tbk.nostr.relay.utils;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;

class RequestPathMatcherTest {

    private static boolean matches(String path, String contextPath, String uri) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
        request.setContextPath(contextPath);
        request.setQueryString("a=b");
        return new RequestPathMatcher(path).matches(request);
    }

    @Test
    void itShouldMatchThePathOnly() {
        for (String path : new String[]{"/", "/relay", "/relay/"}) {
            for (String uri : new String[]{"/", "//evil", "/relay", "/relay/", "/relay//", "/relay/x", "/relays", "/%zz"}) {
                assertThat(matches(path, "", uri)).as("%s at %s", uri, path).isEqualTo(uri.equals(path));
                assertThat(matches(path, "/app", "/app" + uri)).as("/app%s at %s", uri, path).isEqualTo(uri.equals(path));
            }
        }
        assertThat(matches("/relay", "", "/relay;jsessionid=1")).isTrue();
        assertThat(matches("/relay", "", "/%72elay")).isTrue();
    }
}
