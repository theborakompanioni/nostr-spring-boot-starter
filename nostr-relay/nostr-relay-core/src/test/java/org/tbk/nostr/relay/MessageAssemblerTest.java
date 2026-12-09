package org.tbk.nostr.relay;

import org.junit.jupiter.api.Test;
import org.tbk.nostr.relay.request.InvalidRequestException;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertThrows;

class MessageAssemblerTest {

    private static final String EVENT_ID = "a".repeat(64);

    @Test
    void itShouldReturnUnfragmentedMessages() {
        MessageAssembler sut = new MessageAssembler(10);

        assertThat(sut.append("[\"CLOSE\"]", true), is("[\"CLOSE\"]"));
        assertThat(sut.append("0123456789", true), is("0123456789"));
    }

    @Test
    void itShouldAssembleFragments() {
        MessageAssembler sut = new MessageAssembler(10);

        assertThat(sut.append("012", false), is(nullValue()));
        assertThat(sut.append("345", false), is(nullValue()));
        assertThat(sut.append("6789", true), is("0123456789"));

        // ready for the next message
        assertThat(sut.append("ab", false), is(nullValue()));
        assertThat(sut.append("c", true), is("abc"));
    }

    @Test
    void itShouldRefuseTooLargeMessage() {
        MessageAssembler sut = new MessageAssembler(10);

        InvalidRequestException e = assertThrows(InvalidRequestException.class, () -> sut.append("01234567890", true));
        assertThat(e.getMessage(), is("invalid: Message is too large. Maximum length is 10, got 11."));
        assertThat(e.getType().isPresent(), is(false));
        assertThat(e.getSubscriptionId().isPresent(), is(false));
        assertThat(e.getEventId().isPresent(), is(false));

        // ready for the next message
        assertThat(sut.append("abc", true), is("abc"));
    }

    @Test
    void itShouldRefuseTooLargeFragmentedMessage() {
        MessageAssembler sut = new MessageAssembler(10);

        assertThat(sut.append("01234", false), is(nullValue()));
        assertThat(sut.append("56789", false), is(nullValue()));
        assertThat(sut.append("abcde", false), is(nullValue()));
        InvalidRequestException e = assertThrows(InvalidRequestException.class, () -> sut.append("fghij", true));
        assertThat(e.getMessage(), is("invalid: Message is too large. Maximum length is 10, got 20."));

        assertThat(sut.append("0123456789", true), is("0123456789"));
    }

    @Test
    void itShouldReadSubscriptionIdOfTooLargeReqMessage() {
        MessageAssembler sut = new MessageAssembler(100);

        String message = "[\"REQ\", \"sub0\", {\"authors\":[\"%s\"]}]".formatted("b".repeat(200));
        InvalidRequestException e = assertThrows(InvalidRequestException.class, () -> sut.append(message, true));
        assertThat(e.getType().orElseThrow(), is("REQ"));
        assertThat(e.getSubscriptionId().orElseThrow(), is("sub0"));
    }

    @Test
    void itShouldReadSubscriptionIdOfTooLargeCountMessage() {
        MessageAssembler sut = new MessageAssembler(100);

        assertThat(sut.append("[\"COU", false), is(nullValue()));
        assertThat(sut.append("NT\",\"count0\",{\"ids\":[\"%s\"]}]".formatted("c".repeat(200)), false), is(nullValue()));
        InvalidRequestException e = assertThrows(InvalidRequestException.class, () -> sut.append("", true));
        assertThat(e.getType().orElseThrow(), is("COUNT"));
        assertThat(e.getSubscriptionId().orElseThrow(), is("count0"));
    }

    @Test
    void itShouldReadEventIdOfTooLargeEventMessageWithIdFirst() {
        MessageAssembler sut = new MessageAssembler(100);

        String message = "[\"EVENT\",{\"id\":\"%s\",\"content\":\"%s\"}]".formatted(EVENT_ID, "x".repeat(1000));
        InvalidRequestException e = assertThrows(InvalidRequestException.class, () -> sut.append(message, true));
        assertThat(e.getType().orElseThrow(), is("EVENT"));
        assertThat(e.getEventId().orElseThrow(), is(EVENT_ID));
    }

    // e.g. nostr-tools serializes the id after the content
    @Test
    void itShouldReadEventIdOfTooLargeEventMessageWithIdLastSpanningFragments() {
        MessageAssembler sut = new MessageAssembler(100);

        String message = ("[\"EVENT\",{\"content\":\"%s \\\"id\\\":\\\"%s\\\"\",\"tags\":[[\"id\",\"%s\"]], \"id\" : \"%s\",\"sig\":\"\"}]")
                .formatted("x".repeat(1000), "d".repeat(64), "e".repeat(64), EVENT_ID);
        int split = message.indexOf(EVENT_ID) + 10;

        assertThat(sut.append(message.substring(0, 50), false), is(nullValue()));
        assertThat(sut.append(message.substring(50, split), false), is(nullValue()));
        InvalidRequestException e = assertThrows(InvalidRequestException.class, () -> sut.append(message.substring(split), true));
        assertThat(e.getType().orElseThrow(), is("EVENT"));
        assertThat("escaped ids in content and ids in tags are ignored", e.getEventId().orElseThrow(), is(EVENT_ID));
    }

    @Test
    void itShouldNotRequireEventIdOfTooLargeEventMessage() {
        MessageAssembler sut = new MessageAssembler(100);

        String message = "[\"EVENT\",{\"content\":\"%s\"}]".formatted("x".repeat(1000));
        InvalidRequestException e = assertThrows(InvalidRequestException.class, () -> sut.append(message, true));
        assertThat(e.getType().orElseThrow(), is("EVENT"));
        assertThat(e.getEventId().isPresent(), is(false));
    }
}
