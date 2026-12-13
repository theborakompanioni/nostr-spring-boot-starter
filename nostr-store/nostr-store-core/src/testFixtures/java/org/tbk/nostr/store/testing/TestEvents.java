package org.tbk.nostr.store.testing;

import com.google.protobuf.ByteString;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.proto.IdList;
import org.tbk.nostr.proto.KindList;
import org.tbk.nostr.proto.TagFilter;
import org.tbk.nostr.proto.TagValue;
import org.tbk.nostr.util.MoreEvents;

import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Random;

/**
 * Events for store tests: valid ids, random signatures (the store does not verify signatures).
 */
public final class TestEvents {
    private static final Random RANDOM = new Random(21);

    private TestEvents() {
        throw new UnsupportedOperationException();
    }

    public static byte[] bytes(Random random, int length) {
        byte[] bytes = new byte[length];
        random.nextBytes(bytes);
        return bytes;
    }

    public static byte[] pubkey() {
        synchronized (RANDOM) {
            return bytes(RANDOM, 32);
        }
    }

    public static String hex(byte[] bytes) {
        return HexFormat.of().formatHex(bytes);
    }

    public static TagValue tag(String name, String... values) {
        return TagValue.newBuilder().setName(name).addAllValues(Arrays.asList(values)).build();
    }

    public static Event event(byte[] pubkey, int kind, long createdAt, String content, TagValue... tags) {
        return event(pubkey, kind, createdAt, content, List.of(tags));
    }

    public static Event event(byte[] pubkey, int kind, long createdAt, String content, List<TagValue> tags) {
        byte[] sig;
        synchronized (RANDOM) {
            sig = bytes(RANDOM, 64);
        }
        return MoreEvents.withEventId(Event.newBuilder()
                        .setPubkey(ByteString.copyFrom(pubkey))
                        .setKind(kind)
                        .setCreatedAt(createdAt)
                        .setContent(content)
                        .addAllTags(tags))
                .setSig(ByteString.copyFrom(sig))
                .build();
    }

    public static String idHex(Event event) {
        return hex(event.getId().toByteArray());
    }

    public static Filter.Builder filter() {
        return Filter.newBuilder();
    }

    public static IdList ids(byte[]... values) {
        IdList.Builder list = IdList.newBuilder();
        for (byte[] value : values) {
            list.addValues(ByteString.copyFrom(value));
        }
        return list.build();
    }

    public static KindList kinds(int... values) {
        KindList.Builder list = KindList.newBuilder();
        for (int value : values) {
            list.addValues(value);
        }
        return list.build();
    }

    public static TagFilter tagFilter(String name, String... values) {
        return TagFilter.newBuilder().setName(name).addAllValues(Arrays.asList(values)).build();
    }
}
