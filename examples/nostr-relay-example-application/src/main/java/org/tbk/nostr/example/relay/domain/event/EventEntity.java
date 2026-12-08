package org.tbk.nostr.example.relay.domain.event;

import com.google.protobuf.ByteString;
import fr.acinq.bitcoin.ByteVector32;
import fr.acinq.bitcoin.XonlyPublicKey;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NonNull;
import lombok.Value;
import org.hibernate.annotations.BatchSize;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.Fetch;
import org.hibernate.annotations.FetchMode;
import org.jmolecules.ddd.types.AggregateRoot;
import org.jmolecules.ddd.types.Identifier;
import org.springframework.data.domain.AbstractAggregateRoot;
import org.tbk.nostr.base.EventId;
import org.tbk.nostr.example.relay.db.converter.MoreConverter;
import org.tbk.nostr.nips.Nip40;
import org.tbk.nostr.proto.Event;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

@Getter
@Table(name = "event")
public class EventEntity extends AbstractAggregateRoot<EventEntity> implements AggregateRoot<EventEntity, EventEntity.EventEntityId> {

    private final EventEntityId id;

    @Column(name = "pubkey", nullable = false, updatable = false)
    @Convert(converter = MoreConverter.HexToBytesConverter.class)
    private final String pubkey;

    @Column(name = "kind", nullable = false, updatable = false)
    private final int kind;

    @Column(name = "created_at", nullable = false, updatable = false)
    @Convert(converter = MoreConverter.InstantToSecondsConverter.class)
    private final Instant createdAt;

    // Load tags by the ids of the fetched events (in batches). Without this, hibernate loads EAGER collections of
    // query results via a "subselect" that repeats the original query *without* its limit, i.e. it would load the tags
    // of all matching events in the database, even if only a few events have been requested.
    @OneToMany(fetch = FetchType.EAGER, cascade = CascadeType.ALL)
    @Fetch(FetchMode.SELECT)
    @BatchSize(size = 100)
    @JoinColumn(name = "event_id", updatable = false)
    @OrderColumn(name = "position", updatable = false)
    private final List<TagEntity> tags = new ArrayList<>();

    @Column(name = "content", nullable = false, updatable = false)
    private final String content;

    @Column(name = "sig", nullable = false, updatable = false)
    private final byte[] sig;

    @CreationTimestamp
    @Column(name = "first_seen_at")
    @Convert(converter = MoreConverter.InstantToMilliSecondsConverter.class)
    private Instant firstSeenAt;

    @Column(name = "deleted_at")
    @Convert(converter = MoreConverter.InstantToMilliSecondsConverter.class)
    private Instant deletedAt;

    // expires_at is stored in milliseconds
    private static final Instant MAX_EXPIRES_AT = Instant.ofEpochMilli(Long.MAX_VALUE);

    /**
     * Clamps an expiration to the range representable in milliseconds (~292 million years): beyond is never.
     */
    static Instant clampExpiresAt(Instant expiresAt) {
        return expiresAt.isAfter(MAX_EXPIRES_AT) ? MAX_EXPIRES_AT : expiresAt;
    }

    @Column(name = "expires_at")
    @Convert(converter = MoreConverter.InstantToMilliSecondsConverter.class)
    private Instant expiresAt;

    // set when the content of a deleted or expired event has been removed (only a tombstone is left)
    @Column(name = "purged_at", insertable = false, updatable = false)
    @Convert(converter = MoreConverter.InstantToMilliSecondsConverter.class)
    private Instant purgedAt;

    @OneToMany(fetch = FetchType.LAZY, cascade = CascadeType.ALL)
    @JoinColumn(name = "event_id", updatable = false)
    private final List<EventNip50MetaInfoEntity> nip50MetaInfos = new ArrayList<>();

    /**
     * Creates a new {@link EventEntity} for the given {@link Event}.
     *
     * @param event must not be {@literal null}.
     */
    EventEntity(Event event) {
        this.id = EventEntityId.fromEvent(event);
        this.pubkey = HexFormat.of().formatHex(event.getPubkey().toByteArray());
        this.kind = event.getKind();
        this.createdAt = Instant.ofEpochSecond(event.getCreatedAt());
        this.content = event.getContent();
        this.sig = event.getSig().toByteArray();
        // stored with the event (NIP-40): a separate update could fail after the event has been stored, i.e. the event
        // would never expire. Clamped to the range representable in milliseconds (~292 million years): beyond is never.
        this.expiresAt = Nip40.findExpiration(event)
                .map(Nip40.Expiration::instant)
                .map(EventEntity::clampExpiresAt)
                .orElse(null);

        for (int i = 0; i < event.getTagsCount(); i++) {
            this.tags.add(new TagEntity(event.getTags(i), this.id, i));
        }

        registerEvent(new EventEntityEvents.CreatedEvent(this.id));
    }

    public XonlyPublicKey asPublicKey() {
        return new XonlyPublicKey(ByteVector32.fromValidHex(this.pubkey));
    }

    public boolean isDeleted() {
        return deletedAt != null;
    }

    public boolean isPurged() {
        return purgedAt != null;
    }

    public boolean isExpired(Instant now) {
        return expiresAt != null && expiresAt.isBefore(now);
    }

    public Event toNostrEvent() {
        return Event.newBuilder()
                .setId(ByteString.fromHex(this.id.getId()))
                .setPubkey(ByteString.fromHex(this.pubkey))
                .setCreatedAt(this.createdAt.getEpochSecond())
                .setKind(this.kind)
                .addAllTags(this.tags.stream()
                        .map(TagEntity::toNostrTag)
                        .toList())
                .setContent(this.getContent())
                .setSig(ByteString.copyFrom(this.sig))
                .build();
    }

    @Value(staticConstructor = "of")
    public static class EventEntityId implements Identifier {
        public static EventEntityId fromEvent(Event event) {
            return EventEntityId.of(EventId.of(event).toHex());
        }

        @NonNull
        @Column(name = "id", nullable = false, updatable = false)
        @Convert(converter = MoreConverter.HexToBytesConverter.class)
        String id;

        public EventId toEventId() {
            return EventId.fromHex(this.id);
        }
    }
}
