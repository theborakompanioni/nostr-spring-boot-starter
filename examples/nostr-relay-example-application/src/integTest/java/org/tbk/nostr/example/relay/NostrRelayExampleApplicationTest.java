package org.tbk.nostr.example.relay;

import fr.acinq.bitcoin.XonlyPublicKey;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.tbk.nostr.identity.Identity;
import org.tbk.nostr.identity.MoreIdentities;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.relay.config.NostrRelayProperties;
import org.tbk.nostr.template.NostrTemplate;

import java.time.Duration;
import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(classes = NostrRelayTestConfig.class)
@ActiveProfiles("test")
class NostrRelayExampleApplicationTest {

    @Autowired(required = false)
    private ApplicationContext applicationContext;

    @Autowired(required = false)
    private NostrRelayExampleApplicationProperties applicationProperties;

    @Autowired(required = false)
    private NostrRelayProperties relayProperties;

    @Autowired(required = false)
    private NostrTemplate nostrTemplate;

    @Test
    void contextLoads() {
        assertThat(applicationContext, is(notNullValue()));
        assertThat(applicationProperties, is(notNullValue()));
        assertThat(relayProperties, is(notNullValue()));
        assertThat(nostrTemplate, is(notNullValue()));
    }

    /**
     * Interceptors are invoked in order ({@code preHandle}) and in reverse order ({@code postHandle}). Events must be
     * passed on to subscribers after interceptors that might delete the event have been invoked (NIP-09: a deletion
     * request stored concurrently, NIP-01: a newer version stored concurrently). Subscriptions must be added after all
     * other interceptors have accepted the {@code REQ}.
     */
    @Test
    void itShouldInvokeInterceptorsInOrder() {
        org.tbk.nostr.relay.NostrRequestHandlerExecutionChain chain = applicationContext
                .getBean(org.tbk.nostr.relay.NostrRequestHandlerExecutionChain.class);
        @SuppressWarnings("unchecked")
        List<Class<?>> interceptors = ((List<Object>) org.springframework.test.util.ReflectionTestUtils.getField(chain, "interceptors"))
                .stream()
                .<Class<?>>map(Object::getClass)
                .toList();

        int eventStream = interceptors.indexOf(org.tbk.nostr.example.relay.impl.StoreEventStreamSupport.class);
        int deletion = interceptors.indexOf(org.tbk.nostr.relay.nip9.interceptor.DeletionEventHandlerInterceptor.class);
        int replaceable = interceptors.indexOf(org.tbk.nostr.relay.nip1.interceptor.ReplaceableEventInterceptor.class);
        int vanish = interceptors.indexOf(org.tbk.nostr.relay.nip62.interceptor.VanishRequestInterceptor.class);
        int subscription = interceptors.indexOf(org.tbk.nostr.relay.interceptor.SubscriptionInterceptor.class);
        int protectedEvents = interceptors.indexOf(org.tbk.nostr.relay.nip70.interceptor.ProtectedEventInterceptor.class);

        assertThat(interceptors.toString(), interceptors.subList(0, 2), is(List.of(
                org.tbk.nostr.relay.support.plugin.MessagePolicies.class,
                org.tbk.nostr.relay.interceptor.ValidatingEventInterceptor.class)));
        assertThat(interceptors.toString(), protectedEvents > 0 && protectedEvents < eventStream, is(true));
        assertThat(interceptors.toString(), eventStream, is(org.hamcrest.Matchers.greaterThanOrEqualTo(0)));
        assertThat(interceptors.toString(), eventStream < deletion && eventStream < replaceable && eventStream < vanish, is(true));
        assertThat(interceptors.toString(), subscription, is(interceptors.size() - 1));
    }

    @Test
    void itShouldLoadProperties() {
        assertThat(applicationProperties.isStartupEventsEnabled(), is(true));
        assertThat(applicationProperties.getIdentity().isPresent(), is(true));
        assertThat(applicationProperties.getAsyncExecutor().getMaxPoolSize(), is(10));
        assertThat(applicationProperties.getGreeting().isPresent(), is(false));
        assertThat(applicationProperties.getInitialQueryLimit(), is(210));

        assertThat(relayProperties.getMaxLimitPerFilter(), is(2100));
        assertThat(relayProperties.getMaxFilterCount(), is(42));
    }

    @Test
    void itShouldReceiveStartupEvents() {
        XonlyPublicKey applicationPubkey = applicationProperties.getIdentity()
                .map(NostrRelayExampleApplicationProperties.IdentityProperties::getSeed)
                .map(MoreIdentities::fromSeed)
                .map(it -> it.deriveAccount(0L))
                .map(Identity.Account::getPublicKey)
                .orElseThrow();

        List<Event> events = nostrTemplate.fetchEventsByAuthor(applicationPubkey)
                .collectList()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(events.isEmpty(), is(false));
    }
}
