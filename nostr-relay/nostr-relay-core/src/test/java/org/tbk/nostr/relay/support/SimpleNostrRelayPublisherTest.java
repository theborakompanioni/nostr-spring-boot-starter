package org.tbk.nostr.relay.support;

import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticMessageSource;
import org.tbk.nostr.identity.Signer;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.nips.Nip1;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.OkResponse;
import org.tbk.nostr.relay.NostrSupport;
import org.tbk.nostr.relay.interceptor.ValidatingEventInterceptor;
import org.tbk.nostr.relay.validation.DefaultEventValidator;
import org.tbk.nostr.util.MoreEvents;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.doAnswer;

class SimpleNostrRelayPublisherTest {
    private final Signer signer = SimpleSigner.random();
    private final NostrSupport support = mock(NostrSupport.class);
    private final List<Event> passedOn = new ArrayList<>();
    private final SimpleNostrRelayPublisher sut = new SimpleNostrRelayPublisher(
            new ValidatingEventInterceptor(List.of(new DefaultEventValidator()), new StaticMessageSource()), support, passedOn::add);

    private Event event(int kind) {
        return MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM").setKind(kind));
    }

    private void answer(boolean success, String message) {
        doAnswer(it -> Mono.just(OkResponse.newBuilder()
                .setEventId(it.<Event>getArgument(0).getId()).setSuccess(success).setMessage(message).build())).when(support).createEvent(any());
    }

    @Test
    void itShouldStoreAndPassOn() {
        answer(true, "");
        Event event = event(1);
        assertThat(sut.publish(event).getSuccess(), is(true));
        assertThat(passedOn, contains(event));
    }

    @Test
    void itShouldPassOnEphemeralEventsWithoutStoringThem() {
        Event event = event(20_001);
        assertThat(sut.publish(event).getSuccess(), is(true));
        assertThat(passedOn, contains(event));
        verifyNoInteractions(support);
    }

    @Test
    void itShouldNotPassOnDuplicatesAndRequestsToVanish() {
        answer(true, "duplicate: Already have this event.");
        assertThat(sut.publish(event(1)).getSuccess(), is(true));
        answer(true, "");
        assertThat(sut.publish(event(62)).getSuccess(), is(true));
        answer(false, "blocked: no.");
        assertThat(sut.publish(event(1)).getSuccess(), is(false));
        assertThat(passedOn, is(empty()));
    }

    @Test
    void itShouldNotBeCreatedWithoutItsParts() {
        ValidatingEventInterceptor validation = mock(ValidatingEventInterceptor.class);
        assertThrows(NullPointerException.class, () -> new SimpleNostrRelayPublisher(validation, null, passedOn::add));
        assertThrows(NullPointerException.class, () -> new SimpleNostrRelayPublisher(validation, support, null));
    }

    @Test
    void itShouldRefuseWhatClientsMustNotSendEither() {
        Event forged = event(1).toBuilder().setContent("forged").build();
        assertThat(sut.publish(forged).getMessage(), startsWith("invalid:"));
        assertThat(sut.publish(event(22_242)).getMessage(), startsWith("invalid:"));
        verifyNoInteractions(support);
    }
}
