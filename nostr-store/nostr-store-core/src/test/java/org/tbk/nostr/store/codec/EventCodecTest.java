package org.tbk.nostr.store.codec;

import com.google.protobuf.ByteString;
import org.junit.jupiter.api.Test;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.TagValue;
import org.tbk.nostr.proto.json.JsonReader;
import org.tbk.nostr.store.StoredEvent;
import org.tbk.nostr.store.testing.TestEvents;
import org.tbk.nostr.util.MoreEvents;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.tbk.nostr.store.testing.TestEvents.event;
import static org.tbk.nostr.store.testing.TestEvents.pubkey;
import static org.tbk.nostr.store.testing.TestEvents.tag;

class EventCodecTest {

    @Test
    void itShouldSplitTheCanonicalSerialization() {
        Event event = event(pubkey(), 1, 10, "a \"quoted\" \\ text\n", tag("e", "x", "[\"],"), tag("-"));
        PreparedEvent prepared = EventCodec.prepare(event, true);

        assertThat(prepared.tagsJson()).isEqualTo("[[\"e\",\"x\",\"[\\\"],\"],[\"-\"]]");
        assertThat(prepared.contentJson()).isEqualTo("\"a \\\"quoted\\\" \\\\ text\\n\"");
        assertThat(prepared.dKey()).isNull();
        assertThat(prepared.expiresAt()).isNull();
        assertThat(prepared.tagKeys()).containsExactly(TagKeys.tagKey('e', "x"));
    }

    @Test
    void itShouldRoundTripRandomEvents() {
        Random random = new Random(7);
        for (int i = 0; i < 5_000; i++) {
            List<TagValue> tags = new ArrayList<>();
            int tagCount = random.nextInt(6);
            for (int t = 0; t < tagCount; t++) {
                String[] values = new String[random.nextInt(4)];
                for (int v = 0; v < values.length; v++) {
                    values[v] = TagKeysTest.randomValue(random);
                }
                tags.add(tag(random.nextBoolean() ? String.valueOf((char) ('a' + random.nextInt(26))) : TagKeysTest.randomValue(random), values));
            }
            Event event = event(TestEvents.bytes(random, 32), random.nextInt(65_536), random.nextLong(Long.MAX_VALUE),
                    TagKeysTest.randomValue(random) + TagKeysTest.randomValue(random), tags);

            PreparedEvent prepared = EventCodec.prepare(event, true);
            StoredEvent stored = new StoredEvent(i, prepared.id(), prepared.pubkey(), prepared.createdAt(), prepared.kind(),
                    prepared.tagsJson(), prepared.contentJson(), prepared.sig(), prepared.expiresAt());

            // the stored fragments give back the event, and its id
            assertThat(stored.toEvent()).isEqualTo(event);
            assertThat(JsonReader.fromJson(stored.toJson(), Event.newBuilder())).isEqualTo(event);
            assertThat(MoreEvents.calculateEventId(stored.toEvent())).isEqualTo(prepared.id());
            assertThat(EventCodec.parseTags(prepared.tagsJson())).isEqualTo(event.getTagsList());
            assertThat(prepared.tagKeys()).usingRecursiveComparison().isEqualTo(EventCodec.tagKeys(EventCodec.parseTags(prepared.tagsJson())));
        }
    }

    @Test
    void itShouldDeriveTheAddress() {
        assertThat(EventCodec.dKey(1, List.of(tag("d", "x")))).isNull();
        assertThat(EventCodec.dKey(0, List.of(tag("d", "x")))).isEqualTo(TagKeys.valueKey(""));
        assertThat(EventCodec.dKey(10_002, List.of())).isEqualTo(TagKeys.valueKey(""));
        assertThat(EventCodec.dKey(30_000, List.of(tag("e", "y"), tag("d", "x", "z"), tag("d", "other")))).isEqualTo(TagKeys.valueKey("x"));
        assertThat(EventCodec.dKey(30_000, List.of(tag("d"), tag("d", "other")))).isEqualTo(TagKeys.valueKey(""));
        assertThat(EventCodec.dKey(39_999, List.of())).isEqualTo(TagKeys.valueKey(""));
        assertThat(EventCodec.dKey(40_000, List.of(tag("d", "x")))).isNull();
        assertThat(EventCodec.dKey(20_000, List.of(tag("d", "x")))).isNull();
    }

    @Test
    void itShouldParseExpirations() {
        assertThat(EventCodec.expiresAt(List.of())).isNull();
        assertThat(EventCodec.expiresAt(List.of(tag("expiration", "0")))).isZero();
        assertThat(EventCodec.expiresAt(List.of(tag("expiration", "9223372036854775807")))).isEqualTo(Long.MAX_VALUE);
        assertThat(EventCodec.expiresAt(List.of(tag("expiration"), tag("expiration", "x"), tag("expiration", "12", "13"), tag("expiration", "14"))))
                .isEqualTo(12);
        for (String invalid : new String[]{"", "-1", "+1", " 1", "1.0", "1e3", "9223372036854775808", "99999999999999999999", "١"}) {
            assertThat(EventCodec.expiresAt(List.of(tag("expiration", invalid)))).as(invalid).isNull();
        }
    }

    @Test
    void itShouldIndexTheFirstValueOfSingleLetterTags() {
        List<byte[]> keys = EventCodec.tagKeys(List.of(tag("e"), tag("-"), tag("expiration", "1"), tag("é", "x"), tag(""),
                tag("e", "x", "ignored"), tag("e", "x"), tag("E", "x"), tag("t", "")));
        assertThat(keys).containsExactly(TagKeys.tagKey('e', "x"), TagKeys.tagKey('E', "x"), TagKeys.tagKey('t', ""));
    }

    @Test
    void itShouldRefuseInvalidEvents() {
        Event event = event(pubkey(), 1, 10, "x");

        assertThatThrownBy(() -> EventCodec.prepare(event.toBuilder().setContent("y").build(), true))
                .isInstanceOf(InvalidEventException.class);
        assertThat(EventCodec.prepare(event.toBuilder().setContent("y").build(), false).contentJson()).isEqualTo("\"y\"");

        for (Event invalid : List.of(
                event.toBuilder().setId(ByteString.copyFrom(new byte[31])).build(),
                event.toBuilder().setPubkey(ByteString.copyFrom(new byte[33])).build(),
                event.toBuilder().setSig(ByteString.copyFrom(new byte[63])).build(),
                event.toBuilder().setKind(65_536).build(),
                event.toBuilder().setKind(-1).build(),
                event.toBuilder().setCreatedAt(-1).build())) {
            assertThatThrownBy(() -> EventCodec.prepare(invalid, false)).isInstanceOf(InvalidEventException.class);
        }
    }
}
