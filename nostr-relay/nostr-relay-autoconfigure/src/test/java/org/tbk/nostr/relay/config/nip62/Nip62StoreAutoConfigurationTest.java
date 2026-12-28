package org.tbk.nostr.relay.config.nip62;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.tbk.nostr.store.EventStore;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class Nip62StoreAutoConfigurationTest {
    private static final String ENABLED = "org.tbk.nostr.nip62.enabled=true";

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(Nip62AutoConfiguration.class, Nip62StoreAutoConfiguration.class));

    private static EventStore store(boolean appliesVanish) {
        EventStore store = mock(EventStore.class);
        when(store.appliesVanish()).thenReturn(appliesVanish);
        return store;
    }

    @Test
    void itShouldFailIfTheStoreDoesNotApplyAcceptedRequests() {
        runner.withBean(EventStore.class, () -> store(false)).withPropertyValues(ENABLED).run(context -> {
            assertThat(context.getStartupFailure(), is(notNullValue()));
            assertThat(context.getStartupFailure().getMessage(), containsString("the store does not apply them"));
            assertThat(context.getStartupFailure().getMessage(), containsString("org.tbk.nostr.store.apply-vanish-requests"));
        });
    }

    @Test
    void itShouldStartIfTheStoreAppliesAcceptedRequests() {
        runner.withBean(EventStore.class, () -> store(true)).withPropertyValues(ENABLED)
                .run(context -> assertThat(context.getStartupFailure(), is(nullValue())));
    }

    // requests are refused: what the store would do with them does not matter
    @Test
    void itShouldStartIfRequestsAreNotAccepted() {
        runner.withBean(EventStore.class, () -> store(false))
                .run(context -> assertThat(context.getStartupFailure(), is(nullValue())));
    }

    @Test
    void itShouldStartWithoutStore() {
        runner.withPropertyValues(ENABLED)
                .run(context -> assertThat(context.getStartupFailure(), is(nullValue())));
    }
}
