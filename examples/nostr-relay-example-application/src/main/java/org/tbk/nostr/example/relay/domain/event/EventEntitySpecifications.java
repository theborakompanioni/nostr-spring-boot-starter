package org.tbk.nostr.example.relay.domain.event;

import com.google.protobuf.ByteString;
import fr.acinq.bitcoin.ByteVector32;
import fr.acinq.bitcoin.XonlyPublicKey;
import jakarta.persistence.criteria.*;
import org.hibernate.query.criteria.HibernateCriteriaBuilder;
import org.hibernate.query.criteria.JpaSubQuery;
import org.springframework.data.jpa.domain.Specification;
import org.tbk.nostr.base.EventId;
import org.tbk.nostr.base.EventUri;
import org.tbk.nostr.base.IndexedTag;
import org.tbk.nostr.base.Kind;
import org.tbk.nostr.example.relay.db.function.TagValuePrefixFunctionContributor;
import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.proto.TagFilter;
import org.tbk.nostr.util.MoreKinds;

import javax.annotation.Nullable;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

public final class EventEntitySpecifications {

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
        return (root, cq, cb) -> kinds.isEmpty() ? cb.disjunction() : root.get("kind").in(kinds);
    }

    private static Specification<EventEntity> hasPubkeyIn(Collection<String> pubkeysHex) {
        return (root, cq, cb) -> pubkeysHex.isEmpty() ? cb.disjunction() : root.get("pubkey").in(pubkeysHex);
    }

    static Specification<EventEntity> hasIdIn(Collection<String> idsHex) {
        return (root, cq, cb) -> idsHex.isEmpty() ? cb.disjunction() : root.get("id").get("id").in(idsHex);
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
     * <p>The tags carry the kind and creation time of their event: the {@code kinds}, {@code since} and {@code until}
     * of the filter are applied to the tags, too, so that fewer tags (and events) are looked up. Only single-letter
     * tags are indexed ({@code length(name) = 1}, which the query must contain literally to use the partial index).
     *
     * <p>Three strategies are available, because no single query shape performs well in all situations (esp. on
     * sqlite, whose query planner does not choose between them on its own):
     * <ul>
     *     <li>{@code newest != null}: an uncorrelated {@code IN} subquery returning the newest {@code newest} matching
     *     tags, read in the order of the tag index ({@code created_at desc, event_id}) - only these events are looked
     *     up. Applicable if the tag filter is the only condition besides kinds and time, i.e. if no other condition
     *     of the filter can exclude events. Events that are deleted or expired are excluded afterwards, i.e. fewer
     *     events might be returned than requested (NIP-01: "Returning fewer events is acceptable").</li>
     *     <li>{@code correlated == true}: a correlated {@code EXISTS} subquery - efficient when the outer query
     *     is already narrowed down by a selective index (e.g. ids or authors), as only the tags of the candidate events
     *     need to be checked.</li>
     *     <li>otherwise: an uncorrelated {@code IN} subquery - efficient when the tag filter itself is the most
     *     selective condition, as the matching event ids are looked up via index first.</li>
     * </ul>
     * All variants never produce duplicate rows, unlike a plain join on the tags table.
     *
     * <p>All variants also compare the prefixes of the values (see
     * {@link TagValuePrefixFunctionContributor}): postgres indexes {@code event_tag(name, <prefix of value0>, ...)}, as
     * btree index entries are limited in size (~2.7kb), i.e. {@code value0} itself cannot be indexed. The values
     * themselves are always compared, too.
     */
    private static Specification<EventEntity> hasAnyTag(TagFilter tagFilter, Filter filter, boolean correlated, @Nullable Integer newest) {
        if (tagFilter.getValuesCount() == 0) {
            // NIP-01: "If any of these lists is empty, no event can satisfy that condition"
            return (root, query, cb) -> cb.disjunction();
        }

        // tag filters other than single letters are refused (see NostrRequestReader)
        if (!tagFilter.getName().matches("[a-zA-Z]")) {
            throw new IllegalArgumentException("Tag filters must be a single letter (a-z, A-Z), got: '%s'".formatted(tagFilter.getName()));
        }
        IndexedTag indexedTag = IndexedTag.valueOf(tagFilter.getName());
        List<String> values = distinctSorted(tagFilter.getValuesList());

        return (root, query, cb) -> {
            JpaSubQuery<String> subquery = (JpaSubQuery<String>) query.subquery(String.class);
            Root<TagEntity> tag = subquery.from(TagEntity.class);
            Path<String> tagEventId = tag.get("id").get("eventId");
            Path<String> eventId = root.get("id").get("id");
            Path<Instant> tagCreatedAt = tag.get("createdAt");

            List<Predicate> tagMatches = new ArrayList<>();
            tagMatches.add(cb.equal(tag.get("name"), indexedTag.name()));
            tagMatches.add(values.size() == 1 ? cb.equal(tag.get("value0"), values.getFirst()) : tag.get("value0").in(values));
            // `literal` inlines the value into the sql (`value` would bind a parameter)
            tagMatches.add(cb.equal(cb.function(TagValuePrefixFunctionContributor.FUNC_TAG_NAME_LENGTH, Integer.class, tag.get("name")), cb.literal(1)));
            if (filter.getKinds().getValuesCount() > 0) {
                tagMatches.add(tag.get("kind").in(distinctSorted(filter.getKinds().getValuesList())));
            }
            if (filter.hasSince()) {
                tagMatches.add(cb.greaterThanOrEqualTo(tagCreatedAt, toInstant(filter.getSince())));
            }
            if (filter.hasUntil()) {
                tagMatches.add(cb.lessThanOrEqualTo(tagCreatedAt, toInstant(filter.getUntil())));
            }

            Expression<String> prefixOfValue = cb.function(TagValuePrefixFunctionContributor.FUNC_TAG_VALUE_PREFIX, String.class, tag.get("value0"));
            tagMatches.add(prefixOfValue.in(values.stream()
                    // `value` binds a parameter (`literal` would inline the value into the sql)
                    .map(it -> cb.function(TagValuePrefixFunctionContributor.FUNC_TAG_VALUE_PREFIX, String.class, ((HibernateCriteriaBuilder) cb).value(it)))
                    .toList()));

            if (correlated) {
                // created_at and event_id identify the entry in the tag index
                tagMatches.add(cb.equal(tagCreatedAt, root.get("createdAt")));
                tagMatches.add(cb.equal(tagEventId, eventId));
                subquery.select(tagEventId).where(tagMatches.toArray(Predicate[]::new));
                return cb.exists(subquery);
            }

            subquery.select(tagEventId).where(tagMatches.toArray(Predicate[]::new));
            if (newest != null) {
                // each event once (it can match with several tags), in NIP-01 order (newest first, lowest id on ties)
                // like the tag index
                subquery.groupBy(tagCreatedAt, tagEventId)
                        .orderBy(cb.desc(tagCreatedAt), cb.asc(tagEventId))
                        .fetch(newest);
            }
            return eventId.in(subquery);
        };
    }

    public static Specification<EventEntity> hasTagWithoutValues(IndexedTag tagName) {
        return hasTagWithFirstValue(tagName, null);
    }

    /**
     * Matches events having a tag with the given name and first value (or no value, if {@code firstTagValue} is null).
     *
     * <p>Uses a correlated {@code EXISTS} subquery, as this specification is usually combined with selective
     * conditions (e.g. author and kind). See {@link #hasAnyTag(TagFilter, Filter, boolean, Integer)}.
     */
    public static Specification<EventEntity> hasTagWithFirstValue(IndexedTag tagName, @Nullable String firstTagValue) {
        return (root, query, cb) -> {
            Subquery<String> subquery = query.subquery(String.class);
            Root<TagEntity> tag = subquery.from(TagEntity.class);
            Path<String> tagEventId = tag.get("id").get("eventId");

            // sqlite: lookup of the exact entry in the tag index (see hasAnyTag), postgres: via primary key
            subquery.select(tagEventId).where(
                    cb.equal(tag.get("name"), tagName.name()),
                    firstTagValue == null ? cb.isNull(tag.get("value0")) : cb.equal(tag.get("value0"), firstTagValue),
                    cb.equal(cb.function(TagValuePrefixFunctionContributor.FUNC_TAG_NAME_LENGTH, Integer.class, tag.get("name")), cb.literal(1)),
                    cb.equal(tag.get("createdAt"), root.get("createdAt")),
                    cb.equal(tagEventId, root.get("id").get("id"))
            );
            return cb.exists(subquery);
        };
    }

    /**
     * Without duplicates (fewer parameters, same statement for the same values) and sorted (index order).
     */
    private static <T extends Comparable<T>> List<T> distinctSorted(Collection<T> values) {
        return values.stream().distinct().sorted().toList();
    }

    /**
     * @param limit the maximum number of events that are fetched for the filter: lets single tag filters look up the
     *              newest matching events only (see {@link #hasAnyTag(TagFilter, Filter, boolean, Integer)})
     */
    public static Specification<EventEntity> fromFilter(Filter filter, int limit) {
        Specification<EventEntity> idsSpecification = !filter.hasIds() ? empty() : hasIdIn(distinctSorted(filter.getIds().getValuesList().stream()
                .map(it -> EventId.of(it.toByteArray()).toHex())
                .toList()));

        Specification<EventEntity> authorsSpecification = !filter.hasAuthors() ? empty() : hasPubkeyIn(distinctSorted(filter.getAuthors().getValuesList().stream()
                .map(it -> HexFormat.of().formatHex(it.toByteArray()))
                .toList()));

        Specification<EventEntity> kindsSpecification = !filter.hasKinds() ? empty() : hasKindIn(distinctSorted(filter.getKinds().getValuesList()));

        // if the filter already narrows down the result via a selective index, check the tags of the candidates only
        boolean correlatedTagQueries = filter.getIds().getValuesCount() > 0 || filter.getAuthors().getValuesCount() > 0;

        // if no condition besides kinds and time (which are applied to the tags) can exclude events, the newest
        // matching tags determine the result
        boolean tagFirst = filter.getTagsCount() == 1 && !filter.hasIds() && !filter.hasAuthors()
                           && !(filter.hasKinds() && filter.getKinds().getValuesCount() == 0);
        Integer newest = tagFirst ? limit : null;

        // NIP-01: "All conditions of a filter that are specified must match for an event for it to pass the filter."
        Specification<EventEntity> tagsSpecification = Specification.allOf(filter.getTagsList().stream()
                .map(it -> hasAnyTag(it, filter, correlatedTagQueries, newest))
                .toList());

        Specification<EventEntity> sinceSpecification = Optional.of(filter)
                .filter(Filter::hasSince)
                .map(Filter::getSince)
                .map(EventEntitySpecifications::toInstant)
                .map(EventEntitySpecifications::isCreatedAfterInclusive)
                .orElseGet(EventEntitySpecifications::empty);

        Specification<EventEntity> untilSpecification = Optional.of(filter)
                .filter(Filter::hasUntil)
                .map(Filter::getUntil)
                .map(EventEntitySpecifications::toInstant)
                .map(EventEntitySpecifications::isCreatedBeforeInclusive)
                .orElseGet(EventEntitySpecifications::empty);

        // tag-first: kinds and time are applied to the tags only, so that the events are looked up by id (on sqlite,
        // conditions on the events let the planner scan an event index and probe the tags instead)
        Specification<EventEntity> specification = tagFirst ? tagsSpecification : Specification.allOf(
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
