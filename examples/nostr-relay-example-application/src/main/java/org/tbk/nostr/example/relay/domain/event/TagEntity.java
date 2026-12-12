package org.tbk.nostr.example.relay.domain.event;

import com.google.protobuf.ProtocolStringList;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NonNull;
import lombok.Value;
import org.jmolecules.ddd.types.Entity;
import org.jmolecules.ddd.types.Identifier;
import org.tbk.nostr.example.relay.db.converter.MoreConverter;
import org.tbk.nostr.proto.TagValue;
import tools.jackson.jr.ob.JSON;

import javax.annotation.Nullable;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

@Getter
@Table(name = "event_tag")
public class TagEntity implements Entity<EventEntity, TagEntity.TagEntityId> {

    @NonNull
    private final TagEntityId id;

    @NonNull
    @Column(name = "name", nullable = false, updatable = false)
    private final String name;

    @Nullable
    @Column(name = "value0", updatable = false)
    private final String value0;

    @Nullable
    @Column(name = "value1", updatable = false)
    private final String value1;

    @Nullable
    @Column(name = "value2", updatable = false)
    private final String value2;

    @Nullable
    @Column(name = "other_values", updatable = false)
    private final String otherValues;

    // copied from the event (immutable): tag queries find the newest matching events from the tag index alone
    @Column(name = "kind", nullable = false, updatable = false)
    private final int kind;

    @NonNull
    @Column(name = "created_at", nullable = false, updatable = false)
    @Convert(converter = MoreConverter.InstantToSecondsConverter.class)
    private final Instant createdAt;

    /**
     * Creates a new {@link TagEntity} for the given {@link TagValue}.
     *
     * @param tag must not be {@literal null}.
     */
    TagEntity(TagValue tag, EventEntity.EventEntityId eventId, int position, int kind, Instant createdAt) {
        this.id = TagEntityId.create(eventId.getId(), position);
        this.name = tag.getName();
        this.kind = kind;
        this.createdAt = createdAt;

        ProtocolStringList values = tag.getValuesList();
        this.value0 = values.stream().skip(0).findFirst().orElse(null);
        this.value1 = values.stream().skip(1).findFirst().orElse(null);
        this.value2 = values.stream().skip(2).findFirst().orElse(null);
        this.otherValues = tagsToJsonArray(values.stream().skip(3).toList());
    }

    public String getEventId() {
        return this.id.getEventId();
    }

    public int getPosition() {
        return this.id.getPosition();
    }

    public TagValue toNostrTag() {
        return TagValue.newBuilder()
                .setName(this.name)
                .addAllValues(
                        Stream.concat(
                                        Stream.of(value0, value1, value2),
                                        tagsFromJsonArray(otherValues).stream()
                                )
                                .filter(Objects::nonNull)
                                .toList()
                )
                .build();
    }

    @Value(staticConstructor = "of")
    public static class TagEntityId implements Identifier {

        static TagEntityId create(String eventId, int position) {
            return TagEntityId.of(eventId, position);
        }

        @NonNull
        @Column(name = "event_id", nullable = false, updatable = false)
        @Convert(converter = MoreConverter.HexToBytesConverter.class)
        String eventId;

        @Column(name = "position", updatable = false)
        int position;
    }

    private static List<String> tagsFromJsonArray(@Nullable String json) {
        if (json == null) {
            return Collections.emptyList();
        }

        @SuppressWarnings("unchecked")
        List<String> tags = (List<String>) JSON.std.anyFrom(json);
        return tags;
    }

    private static @Nullable String tagsToJsonArray(List<String> tags) {
        if (tags.isEmpty()) {
            return null;
        }

        return JSON.std.composeString()
                .addPOJO(tags)
                .finish();
    }
}
