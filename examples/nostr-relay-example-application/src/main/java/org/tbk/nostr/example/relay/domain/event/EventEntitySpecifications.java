package org.tbk.nostr.example.relay.domain.event;

import com.github.pemistahl.lingua.api.Language;
import com.google.protobuf.ByteString;
import com.google.protobuf.Descriptors;
import fr.acinq.bitcoin.ByteVector32;
import fr.acinq.bitcoin.XonlyPublicKey;
import jakarta.persistence.criteria.*;
import org.hibernate.query.criteria.HibernateCriteriaBuilder;
import org.springframework.data.jpa.domain.Specification;
import org.tbk.nostr.base.EventId;
import org.tbk.nostr.base.EventUri;
import org.tbk.nostr.base.IndexedTag;
import org.tbk.nostr.base.Kind;
import org.tbk.nostr.example.relay.db.dialect.CustomPostgresDialect;
import org.tbk.nostr.example.relay.db.function.Md5HexFunctionContributor;
import org.tbk.nostr.example.relay.impl.nip50.Nip50SearchTerm;
import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.proto.TagFilter;
import org.tbk.nostr.util.MoreKinds;

import javax.annotation.Nullable;
import java.time.Instant;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

public final class EventEntitySpecifications {

    /**
     * How tag values are indexed, so that tag queries can be written to use the index.
     */
    public enum TagValueIndex {
        /**
         * An index on {@code event_tag(name, value0)}.
         */
        PLAIN,
        /**
         * An index on {@code event_tag(name, md5(value0))} - used on postgres, as btree index entries are limited
         * in size (~2.7kb), so {@code value0} itself cannot be indexed.
         */
        MD5
    }

    public static Specification<EventEntity> hasPubkey(XonlyPublicKey pubkey) {
        return (root, cq, cb) -> cb.equal(root.get("pubkey"), pubkey.value.toHex());
    }

    public static Specification<EventEntity> hasPubkey(ByteString pubkey) {
        return hasPubkey(new XonlyPublicKey(new ByteVector32(pubkey.toByteArray())));
    }

    public static Specification<EventEntity> hasKind(Kind kind) {
        return hasKind(kind.getValue());
    }

    /**
     * Matches the events referenced by the given coordinates ("a" tag): all versions of a replaceable event
     * ({@code <kind>:<pubkey>:}) or of an addressable event ({@code <kind>:<pubkey>:<d tag value>}).
     * Coordinates of other kinds (e.g. regular events or deletion events) do not match any event.
     */
    public static Specification<EventEntity> matches(EventUri eventUri) {
        int kind = eventUri.getKind().getValue();
        Specification<EventEntity> spec = hasPubkey(ByteString.fromHex(eventUri.getPublicKeyHex()))
                .and(hasKind(kind));

        if (MoreKinds.isReplaceable(kind)) {
            return spec;
        }
        if (MoreKinds.isAddressable(kind)) {
            String identifier = eventUri.getIdentifier().orElse("");
            Specification<EventEntity> identifierSpec = identifier.isEmpty()
                    ? Specification.anyOf(hasTagWithFirstValue(IndexedTag.d, ""), hasTagWithoutValues(IndexedTag.d))
                    : hasTagWithFirstValue(IndexedTag.d, identifier);
            return spec.and(identifierSpec);
        }
        return (root, query, cb) -> cb.disjunction();
    }

    public static Specification<EventEntity> hasKind(int kind) {
        return (root, cq, cb) -> cb.equal(root.get("kind"), kind);
    }

    private static Specification<EventEntity> hasKindIn(Collection<Integer> kinds) {
        return (root, cq, cb) -> root.get("kind").in(kinds);
    }

    private static Specification<EventEntity> hasPubkeyIn(Collection<String> pubkeysHex) {
        return (root, cq, cb) -> root.get("pubkey").in(pubkeysHex);
    }

    static Specification<EventEntity> hasIdIn(Collection<String> idsHex) {
        return (root, cq, cb) -> root.get("id").get("id").in(idsHex);
    }

    public static Specification<EventEntity> hasId(EventId eventId) {
        return (root, cq, cb) -> cb.equal(root.get("id").get("id"), eventId.toHex());
    }

    public static Specification<EventEntity> hasId(ByteString eventId) {
        return hasId(EventId.of(eventId.toByteArray()));
    }

    public static Specification<EventEntity> isCreatedBefore(Instant now) {
        return (root, query, cb) -> cb.lessThan(root.get("createdAt"), now);
    }

    public static Specification<EventEntity> isCreatedBeforeInclusive(Instant now) {
        return (root, query, cb) -> cb.lessThanOrEqualTo(root.get("createdAt"), now);
    }

    public static Specification<EventEntity> isCreatedAfter(Instant now) {
        return (root, query, cb) -> cb.greaterThan(root.get("createdAt"), now);
    }

    public static Specification<EventEntity> isCreatedAfterInclusive(Instant now) {
        return (root, query, cb) -> cb.greaterThanOrEqualTo(root.get("createdAt"), now);
    }

    public static Specification<EventEntity> isNotExpired() {
        return isNotExpired(Instant.now());
    }

    public static Specification<EventEntity> isNotExpired(Instant now) {
        return Specification.not(isExpired(now));
    }

    public static Specification<EventEntity> isExpired(Instant now) {
        return (root, query, cb) -> cb.and(cb.isNotNull(root.get("expiresAt")), cb.lessThanOrEqualTo(root.get("expiresAt"), now));
    }

    public static Specification<EventEntity> isNotDeleted() {
        return Specification.not(isDeleted());
    }

    public static Specification<EventEntity> isDeleted() {
        return (root, cq, cb) -> cb.isNotNull(root.get("deletedAt"));
    }

    /**
     * Matches events having at least one tag with the given name and a first value contained in the given tag filter.
     *
     * <p>Two strategies are available, because no single query shape performs well in all situations (esp. on sqlite,
     * whose query planner does not choose between them on its own):
     * <ul>
     *     <li>{@code correlated == true}: a correlated {@code EXISTS} subquery - efficient when the outer query
     *     is already narrowed down by a selective index (e.g. ids or authors), as only the tags of the candidate events
     *     need to be checked.</li>
     *     <li>{@code correlated == false}: an uncorrelated {@code IN} subquery - efficient when the tag filter itself
     *     is the most selective condition, as the matching event ids are looked up via index first
     *     (see {@link TagValueIndex}).</li>
     * </ul>
     * Both variants never produce duplicate rows, unlike a plain join on the tags table.
     */
    private static Specification<EventEntity> hasAnyTag(TagFilter tagFilter, boolean correlated, TagValueIndex tagValueIndex) {
        if (tagFilter.getValuesCount() == 0) {
            // NIP-01: "If any of these lists is empty, no event can satisfy that condition"
            return (root, query, cb) -> cb.disjunction();
        }
        if (tagFilter.getName().length() != 1) {
            return empty();
        }

        IndexedTag indexedTag = IndexedTag.valueOf(tagFilter.getName());
        List<String> values = tagFilter.getValuesList();

        return (root, query, cb) -> {
            Subquery<String> subquery = query.subquery(String.class);
            Root<TagEntity> tag = subquery.from(TagEntity.class);
            Path<String> tagEventId = tag.get("id").get("eventId");
            Path<String> eventId = root.get("id").get("id");

            Predicate tagMatches = cb.and(
                    cb.equal(tag.get("name"), indexedTag.name()),
                    values.size() == 1 ? cb.equal(tag.get("value0"), values.getFirst()) : tag.get("value0").in(values)
            );

            if (!correlated && tagValueIndex == TagValueIndex.MD5) {
                // hashes of the parameters are computed by the database, as `md5(text)` depends on its encoding
                Expression<String> md5OfValue = cb.function(Md5HexFunctionContributor.FUNC_MD5_HEX, String.class, tag.get("value0"));
                tagMatches = cb.and(tagMatches, md5OfValue.in(values.stream()
                        // `value` binds a parameter (`literal` would inline the value into the sql)
                        .map(it -> cb.function(Md5HexFunctionContributor.FUNC_MD5_HEX, String.class, ((HibernateCriteriaBuilder) cb).value(it)))
                        .toList()));
            }

            if (correlated) {
                subquery.select(tagEventId).where(cb.equal(tagEventId, eventId), tagMatches);
                return cb.exists(subquery);
            } else {
                subquery.select(tagEventId).where(tagMatches);
                return eventId.in(subquery);
            }
        };
    }

    public static Specification<EventEntity> hasTagWithoutValues(IndexedTag tagName) {
        return hasTagWithFirstValue(tagName, null);
    }

    /**
     * Matches events having a tag with the given name and first value (or no value, if {@code firstTagValue} is null).
     *
     * <p>Uses a correlated {@code EXISTS} subquery, as this specification is usually combined with selective
     * conditions (e.g. author and kind). See {@link #hasAnyTag(TagFilter, boolean, TagValueIndex)}.
     */
    public static Specification<EventEntity> hasTagWithFirstValue(IndexedTag tagName, @Nullable String firstTagValue) {
        return (root, query, cb) -> {
            Subquery<String> subquery = query.subquery(String.class);
            Root<TagEntity> tag = subquery.from(TagEntity.class);
            Path<String> tagEventId = tag.get("id").get("eventId");

            subquery.select(tagEventId).where(
                    cb.equal(tagEventId, root.get("id").get("id")),
                    cb.equal(tag.get("name"), tagName.name()),
                    firstTagValue == null ? cb.isNull(tag.get("value0")) : cb.equal(tag.get("value0"), firstTagValue)
            );
            return cb.exists(subquery);
        };
    }

    private static final Descriptors.FieldDescriptor untilFieldDescriptor = Filter.getDescriptor().findFieldByNumber(Filter.UNTIL_FIELD_NUMBER);
    private static final Descriptors.FieldDescriptor sinceFieldDescriptor = Filter.getDescriptor().findFieldByNumber(Filter.SINCE_FIELD_NUMBER);

    public static Specification<EventEntity> fromFilter(Filter filter, TagValueIndex tagValueIndex) {
        Specification<EventEntity> idsSpecification = filter.getIdsCount() == 0 ? empty() : hasIdIn(filter.getIdsList().stream()
                .map(it -> EventId.of(it.toByteArray()).toHex())
                .toList());

        Specification<EventEntity> authorsSpecification = filter.getAuthorsCount() == 0 ? empty() : hasPubkeyIn(filter.getAuthorsList().stream()
                .map(it -> HexFormat.of().formatHex(it.toByteArray()))
                .toList());

        Specification<EventEntity> kindsSpecification = filter.getKindsCount() == 0 ? empty() : hasKindIn(filter.getKindsList());

        // if the filter already narrows down the result via a selective index, check the tags of the candidates only
        boolean correlatedTagQueries = filter.getIdsCount() > 0 || filter.getAuthorsCount() > 0;

        // NIP-01: "All conditions of a filter that are specified must match for an event for it to pass the filter."
        Specification<EventEntity> tagsSpecification = Specification.allOf(filter.getTagsList().stream()
                .map(it -> hasAnyTag(it, correlatedTagQueries, tagValueIndex))
                .toList());

        Specification<EventEntity> sinceSpecification = Optional.of(filter)
                .filter(it -> it.hasField(sinceFieldDescriptor))
                .map(Filter::getSince)
                .map(EventEntitySpecifications::toInstant)
                .map(EventEntitySpecifications::isCreatedAfterInclusive)
                .orElseGet(EventEntitySpecifications::empty);

        Specification<EventEntity> untilSpecification = Optional.of(filter)
                .filter(it -> it.hasField(untilFieldDescriptor))
                .map(Filter::getUntil)
                .map(EventEntitySpecifications::toInstant)
                .map(EventEntitySpecifications::isCreatedBeforeInclusive)
                .orElseGet(EventEntitySpecifications::empty);

        Specification<EventEntity> specification = Specification.allOf(
                idsSpecification,
                authorsSpecification,
                kindsSpecification,
                tagsSpecification,
                sinceSpecification,
                untilSpecification
        );

        // an empty filter matches all events: return an explicit predicate, as a missing (null) predicate would be
        // ignored when combined with other filters via `Specification.anyOf` (and would not match all events then).
        return (root, query, cb) -> {
            Predicate predicate = specification.toPredicate(root, query, cb);
            return predicate != null ? predicate : cb.conjunction();
        };
    }

    static Specification<EventEntity> searchSqlite(Nip50SearchTerm term) {
        return (root, query, criteriaBuilder) -> {
            // TODO: What about queries without terms, and just options, e.g. "language:en"?
            if (!term.hasSearchTerm()) {
                return null;
            }

            Join<TagEntity, EventEntity> metaInfo = root.join("nip50MetaInfos");
            query.orderBy(criteriaBuilder.desc(root.get("id"))); // "ORDER BY" needed to get more than one result
            return criteriaBuilder.and(
                    term.getOptions().getLanguage()
                            .map(Language::getIsoCode639_1)
                            .map(it -> criteriaBuilder.equal(metaInfo.get("language"), it.name()))
                            .orElseGet(() -> criteriaBuilder.isNotNull(metaInfo.get("language"))),
                    criteriaBuilder.equal(metaInfo.get("eventNip50MetaInfoEntity"), term.getSearch())
            );
        };
    }

    static Specification<EventEntity> searchPostgres(Nip50SearchTerm term) {
        return (root, query, criteriaBuilder) -> {
            // TODO: What about queries without terms, and just options, e.g. "language:en"?
            if (!term.hasSearchTerm()) {
                return null;
            }
            Join<TagEntity, EventEntity> metaInfo = root.join("nip50MetaInfos");

            return criteriaBuilder.and(
                    term.getOptions().getLanguage()
                            .map(Language::getIsoCode639_1)
                            .map(it -> criteriaBuilder.equal(metaInfo.get("language"), it.name()))
                            .orElseGet(() -> criteriaBuilder.isNotNull(metaInfo.get("language"))),
                    criteriaBuilder.isTrue(
                            criteriaBuilder.function(
                                    CustomPostgresDialect.FUNC_TSVECTOR_MATCH,
                                    Boolean.class,
                                    metaInfo.get("eventNip50MetaInfoEntity"),
                                    criteriaBuilder.function("websearch_to_tsquery", String.class, criteriaBuilder.literal(term.getSearch()))
                            )
                    )
            );
        };
    }

    public static Specification<EventEntity> empty() {
        return (root, query, builder) -> null;
    }

    /**
     * Converts the given epoch seconds of {@code since}/{@code until} to an {@link Instant}, saturating at the bounds of
     * {@link Instant}: the timestamps of stored events are always within these bounds, so the result of a query is the
     * same (e.g. a huge {@code until} matches all events, a huge {@code since} none).
     */
    private static Instant toInstant(long epochSeconds) {
        return Instant.ofEpochSecond(Math.clamp(epochSeconds, Instant.MIN.getEpochSecond(), Instant.MAX.getEpochSecond()));
    }
}
