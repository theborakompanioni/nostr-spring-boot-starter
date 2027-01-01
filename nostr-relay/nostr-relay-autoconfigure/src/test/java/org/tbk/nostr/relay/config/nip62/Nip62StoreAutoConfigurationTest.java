package org.tbk.nostr.relay.config.nip62;

import com.google.protobuf.ByteString;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.relay.interceptor.AccessControlExemption;
import org.tbk.nostr.store.EventStore;
import org.tbk.nostr.store.StoredEvent;

import java.util.List;
import java.util.function.Consumer;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class Nip62StoreAutoConfigurationTest {
    private static final String ENABLED = "org.tbk.nostr.nip62.enabled=true";

    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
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

    private static final ByteString AUTHOR = ByteString.copyFrom(new byte[32]);

    private void withExemption(EventStore store, Consumer<AccessControlExemption> consumer) {
        runner.withBean(EventStore.class, () -> store).withPropertyValues(ENABLED).run(context -> {
            assertThat(context.getStartupFailure(), is(nullValue()));
            consumer.accept(context.getBean(AccessControlExemption.class));
        });
    }

    private static Event event(int kind) {
        return Event.newBuilder().setPubkey(AUTHOR).setKind(kind).build();
    }

    @Test
    void itShouldExemptVanishOfAuthorWithEvents() {
        EventStore store = store(true);
        when(store.query(any(Filter.class))).thenAnswer(invocation -> {
            Filter filter = invocation.getArgument(0);
            boolean match = filter.getLimit() == 1 && filter.getAuthors().getValuesList().equals(List.of(AUTHOR));
            return match ? List.of(mock(StoredEvent.class)) : List.of();
        });
        withExemption(store, it -> assertThat(it.isExempt(event(62)), is(true)));
    }

    @Test
    void itShouldExemptRepeatedVanish() {
        EventStore store = store(true);
        when(store.query(any(Filter.class))).thenReturn(List.of());
        when(store.isVanished(AUTHOR.toByteArray())).thenReturn(true);
        withExemption(store, it -> assertThat(it.isExempt(event(62)), is(true)));
    }

    @Test
    void itShouldNotExemptVanishOfStranger() {
        EventStore store = store(true);
        when(store.query(any(Filter.class))).thenReturn(List.of());
        withExemption(store, it -> assertThat(it.isExempt(event(62)), is(false)));
    }

    @Test
    void itShouldNotExemptOtherKinds() {
        EventStore store = store(true);
        withExemption(store, it -> assertThat(it.isExempt(event(1)), is(false)));
        verify(store, never()).query(any(Filter.class));
        verify(store, never()).isVanished(any());
    }

    @Test
    void itShouldHaveNoExemptionIfRequestsAreNotAccepted() {
        runner.withBean(EventStore.class, () -> store(true))
                .run(context -> assertThat(context.getBeansOfType(AccessControlExemption.class).values(), is(empty())));
    }
}
