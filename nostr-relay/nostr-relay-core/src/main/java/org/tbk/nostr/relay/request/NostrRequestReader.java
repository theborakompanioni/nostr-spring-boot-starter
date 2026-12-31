package org.tbk.nostr.relay.request;

import com.google.protobuf.ByteString;
import org.tbk.nostr.proto.CloseRequest;
import org.tbk.nostr.proto.CountRequest;
import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.proto.IdList;
import org.tbk.nostr.proto.KindList;
import org.tbk.nostr.proto.ReqRequest;
import org.tbk.nostr.proto.Request;
import org.tbk.nostr.proto.TagFilter;
import org.tbk.nostr.proto.json.InvalidMessageException;
import org.tbk.nostr.proto.json.JsonReader;
import tools.jackson.jr.ob.JSON;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads messages from clients and applies the filter semantics of NIP-01 to {@code REQ} and {@code COUNT} messages.
 *
 * <p>Filters are read from the raw JSON and normalized, so that all following components can rely on the following:
 * <ul>
 *     <li>Filters that cannot match any event are removed, i.e. filters with an empty list (e.g. {@code "ids": []} or
 *     {@code "#e": []}), with {@code "until": 0} (events with {@code created_at} 0 are rejected), or with
 *     {@code since} greater than {@code until}. A {@code REQ} message might have no filters at all afterwards: no
 *     stored events will be returned and no events will match the subscription.</li>
 *     <li>Every filter of a {@code REQ} message has a {@code limit}: filters without one get the default limit (or
 *     the number of its {@code ids}, if greater), filters exceeding the maximum limit are clamped (see NIP-11 {@code default_limit} and {@code max_limit}).
 *     A {@code limit} of zero means that no stored events must be returned for the filter (live events still match).
 *     The {@code limit} of filters of {@code COUNT} messages is ignored (and not set).</li>
 *     <li>Values are distinct. {@code ids}, {@code authors}, {@code #e} and {@code #p} contain 32-byte values only
 *     (as these must be 64-character lowercase hex strings), and kinds are between 0 and 65535.</li>
 *     <li>Tag filters have single-letter names (a-z, A-Z): others are refused with an {@code unsupported:}
 *     prefix.</li>
 * </ul>
 *
 * <p>For compatibility with other relays, {@code null} values of {@code since}, {@code until}, {@code limit} and
 * tag filters are treated like absent attributes, and integral floating point numbers (e.g. {@code 1.0}) are accepted as integers.
 *
 * <p>The event id of {@code EVENT} and {@code AUTH} messages must be a 64-character lowercase hex string (as other ids
 * must not be sent back, e.g. in {@code OK} messages).
 *
 * <p>The subscription id of {@code CLOSE} messages is validated like the one of {@code REQ} and {@code COUNT} messages.
 *
 * <p>Messages violating the protocol are rejected with an {@link InvalidRequestException}.
 * All other messages are read with {@link JsonReader}.
 */
public class NostrRequestReader {
    private static final Pattern HEX_64_PATTERN = Pattern.compile("^[0-9a-f]{64}$");
    // the type of messages read by JsonReader only (types written differently, e.g. escaped, are found by parsing the message)
    private static final Pattern EVENT_MESSAGE_PATTERN = Pattern.compile("^[ \\t\\r\\n]*\\[[ \\t\\r\\n]*\"(EVENT|AUTH)\"");
    private static final Pattern TAG_FILTER_KEY_PATTERN = Pattern.compile("^#[a-zA-Z]$");

    /**
     * The maximum length of subscription ids (NIP-01: "an arbitrary, non-empty string of max length 64 chars").
     */
    public static final int MAX_SUBSCRIPTION_ID_LENGTH = 64;
    private static final int EVENT_ID_BYTES = 32;
    private static final int MAX_KIND = 65_535;

    private static final Set<String> NULLABLE_FILTER_KEYS = Set.of("since", "until", "limit");

    private static final JSON json = JSON.std.with(JSON.Feature.FAIL_ON_DUPLICATE_MAP_KEYS)
            // read floating point numbers exactly (e.g. `10.0000000000000001` must not be read as `10`)
            .with(JSON.Feature.USE_BIG_DECIMAL_FOR_FLOATS);

    // only to read the subscription id or event id of messages that cannot be read otherwise (e.g. duplicate keys)
    private static final JSON lenientJson = JSON.std.without(JSON.Feature.FAIL_ON_DUPLICATE_MAP_KEYS);

    private final int defaultLimit;

    private final int maxLimit;

    /**
     * @param defaultLimit the limit of filters without a limit
     * @param maxLimit     the maximum limit of a filter: higher limits are clamped to this value
     */
    public NostrRequestReader(int defaultLimit, int maxLimit) {
        if (maxLimit <= 0) {
            throw new IllegalArgumentException("'maxLimit' must be greater than zero");
        }
        if (defaultLimit <= 0 || defaultLimit > maxLimit) {
            throw new IllegalArgumentException("'defaultLimit' must be greater than zero and less than or equal to 'maxLimit'");
        }
        this.defaultLimit = defaultLimit;
        this.maxLimit = maxLimit;
    }

    public int getDefaultLimit() {
        return defaultLimit;
    }

    public int getMaxLimit() {
        return maxLimit;
    }

    public Request read(String message) {
        Matcher eventMessage = EVENT_MESSAGE_PATTERN.matcher(message);
        if (eventMessage.lookingAt()) {
            return readEvent(eventMessage.group(1), message);
        }

        Object value;
        try {
            value = json.anyFrom(message);
        } catch (Exception e) {
            // let JsonReader describe the error
            try {
                return JsonReader.fromJson(message, Request.newBuilder());
            } catch (InvalidMessageException ime) {
                throw withRespondableContext(ime, message);
            }
        }
        List<?> values = value instanceof List<?> list ? list : List.of();
        String type = !values.isEmpty() && values.getFirst() instanceof String it ? it : "";
        return switch (type) {
            case "REQ", "COUNT" -> readFilters(type, values);
            case "CLOSE" -> readClose(values);
            case "EVENT", "AUTH" -> readEvent(type, message);
            default -> JsonReader.fromJson(message, Request.newBuilder());
        };
    }

    private Request readFilters(String type, List<?> values) {
        String subscriptionId = readSubscriptionId(type, values);

        boolean isReq = "REQ".equals(type);
        List<Filter> filters = new ArrayList<>(values.size() - 2);
        for (Object value : values.subList(2, values.size())) {
            if (!(value instanceof Map<?, ?> filter)) {
                throw new InvalidRequestException("invalid: Filter must be an object.", type, subscriptionId);
            }
            try {
                readFilter(filter, isReq).ifPresent(filters::add);
            } catch (UnsupportedFilterException e) {
                throw new InvalidRequestException("unsupported: %s".formatted(e.getMessage()), type, subscriptionId, e);
            } catch (IllegalArgumentException e) {
                throw new InvalidRequestException("invalid: %s".formatted(e.getMessage()), type, subscriptionId, e);
            }
        }

        if (isReq) {
            return Request.newBuilder()
                    .setReq(ReqRequest.newBuilder()
                            .setId(subscriptionId)
                            .addAllFilters(filters)
                            .build())
                    .build();
        }
        return Request.newBuilder()
                .setCount(CountRequest.newBuilder()
                        .setId(subscriptionId)
                        .addAllFilters(filters)
                        .build())
                .build();
    }

    /**
     * No {@code CLOSED} message is sent for invalid {@code CLOSE} messages (there is no subscription to end):
     * the exception does not carry the subscription id, i.e. the client is notified with a {@code NOTICE}.
     */
    private static Request readClose(List<?> values) {
        String subscriptionId;
        try {
            subscriptionId = readSubscriptionId("CLOSE", values.size() == 2 ? values : List.of());
        } catch (InvalidRequestException e) {
            throw new InvalidRequestException(e.getMessage(), "CLOSE", null);
        }
        return Request.newBuilder()
                .setClose(CloseRequest.newBuilder()
                        .setId(subscriptionId)
                        .build())
                .build();
    }

    private static String readSubscriptionId(String type, List<?> values) {
        if (values.size() < 2 || !(values.get(1) instanceof String subscriptionId)) {
            throw new InvalidRequestException("invalid: Subscription id must be a string.", type, null);
        }
        if (subscriptionId.isEmpty() || subscriptionId.length() > MAX_SUBSCRIPTION_ID_LENGTH) {
            throw new InvalidRequestException("invalid: Subscription id must be a non-empty string of max length %d."
                    .formatted(MAX_SUBSCRIPTION_ID_LENGTH), type, subscriptionId);
        }
        return subscriptionId;
    }

    /**
     * Lets the error be answered with {@code CLOSED} or {@code OK} (instead of a {@code NOTICE}) if the subscription id
     * or event id of the message can be sent back, e.g. for duplicate keys.
     */
    private static RuntimeException withRespondableContext(InvalidMessageException e, String message) {
        List<?> values;
        try {
            values = lenientJson.anyFrom(message) instanceof List<?> list ? list : List.of();
        } catch (Exception malformed) {
            return e;
        }
        String type = !values.isEmpty() && values.getFirst() instanceof String it ? it : null;
        String subscriptionId = ("REQ".equals(type) || "COUNT".equals(type)) && values.size() > 1
                                && values.get(1) instanceof String it && !it.isEmpty() && it.length() <= MAX_SUBSCRIPTION_ID_LENGTH ? it : null;
        String eventId = ("EVENT".equals(type) || "AUTH".equals(type)) && values.size() > 1 && values.get(1) instanceof Map<?, ?> event
                         && event.get("id") instanceof String id && HEX_64_PATTERN.matcher(id).matches() ? id : null;
        if (subscriptionId == null && eventId == null) {
            return e;
        }
        return new InvalidRequestException("invalid: " + e.getMessage(), type, subscriptionId, eventId, e);
    }

    private static Request readEvent(String type, String message) {
        Request request;
        try {
            request = JsonReader.fromJson(message, Request.newBuilder());
        } catch (InvalidMessageException e) {
            throw unreadableEvent(type, e, message);
        }
        // JsonReader accepts lowercase hex only, but of any length
        ByteString eventId = (request.hasAuth() ? request.getAuth().getEvent() : request.getEvent().getEvent()).getId();
        if (eventId.size() != EVENT_ID_BYTES) {
            throw nonCanonicalEventId(type);
        }
        return request;
    }

    private static RuntimeException unreadableEvent(String type, InvalidMessageException e, String message) {
        String eventId = e.getEventId().orElse(null);
        if (eventId != null) {
            // NIP-01 and NIP-42: an OK is possible, as the id can be sent back
            return new InvalidRequestException("invalid: " + e.getMessage(), type, null, eventId, e);
        }
        if (e.getType().isEmpty()) {
            // not parsed at all, e.g. malformed JSON or duplicate keys
            return withRespondableContext(e, message);
        }
        // parsed again to tell ids that must not be sent back from missing ones
        boolean hasStringId = json.anyFrom(message) instanceof List<?> values && values.size() > 1
                              && values.get(1) instanceof Map<?, ?> event && event.get("id") instanceof String;
        return hasStringId ? nonCanonicalEventId(type) : e;
    }

    // without the id, as it must not be sent back
    private static InvalidRequestException nonCanonicalEventId(String type) {
        return new InvalidRequestException("invalid: Event id must be a 64-character lowercase hex string.", type, null);
    }

    private Optional<Filter> readFilter(Map<?, ?> filter, boolean applyLimit) {
        Filter.Builder builder = Filter.newBuilder();

        boolean matchesNothing = false;
        Long since = null;
        Long until = null;
        Long limit = null;

        for (Map.Entry<?, ?> entry : filter.entrySet()) {
            String key = String.valueOf(entry.getKey());
            Object value = entry.getValue();

            if (value == null && (NULLABLE_FILTER_KEYS.contains(key) || key.startsWith("#"))) {
                // tolerated (like other relays do): `null` is treated like an absent attribute
                continue;
            }

            switch (key) {
                case "ids" -> {
                    Set<String> ids = readHexValues(key, value);
                    matchesNothing |= ids.isEmpty();
                    builder.setIds(IdList.newBuilder().addAllValues(ids.stream().map(ByteString::fromHex).toList()));
                }
                case "authors" -> {
                    Set<String> authors = readHexValues(key, value);
                    matchesNothing |= authors.isEmpty();
                    builder.setAuthors(IdList.newBuilder().addAllValues(authors.stream().map(ByteString::fromHex).toList()));
                }
                case "kinds" -> {
                    Set<Integer> kinds = readKinds(key, value);
                    matchesNothing |= kinds.isEmpty();
                    builder.setKinds(KindList.newBuilder().addAllValues(kinds));
                }
                case "since" -> {
                    since = readNonNegativeLong(key, value);
                    builder.setSince(since);
                }
                case "until" -> {
                    until = readNonNegativeLong(key, value);
                    builder.setUntil(until);
                }
                case "limit" -> limit = readNonNegativeLong(key, value);
                case "search" -> {
                    if (!(value instanceof String search)) {
                        throw new IllegalArgumentException("'search' must be a string.");
                    }
                    builder.setSearch(search);
                }
                default -> {
                    if (key.startsWith("#")) {
                        if (!TAG_FILTER_KEY_PATTERN.matcher(key).matches()) {
                            // ignoring it would match more events than requested (NIP-01 defines single letters only)
                            throw new UnsupportedFilterException("Tag filters must be a single letter (a-z, A-Z).");
                        }
                        String name = key.substring(1);
                        Set<String> tagValues = "e".equals(name) || "p".equals(name)
                                ? readHexValues(key, value)
                                : readStrings(key, value);
                        matchesNothing |= tagValues.isEmpty();
                        builder.addTags(TagFilter.newBuilder()
                                .setName(name)
                                .addAllValues(tagValues)
                                .build());
                    }
                    // other (unknown) attributes are ignored
                }
            }
        }

        // events with `created_at` 0 are not accepted, i.e. `until: 0` cannot match any event
        matchesNothing |= until != null && until == 0L;
        matchesNothing |= since != null && until != null && since > until;

        if (matchesNothing) {
            return Optional.empty();
        }

        if (applyLimit) {
            // filters without limit, but with ids, should not be truncated by the default limit
            long effectiveLimit = limit != null ? limit : Math.max(defaultLimit, builder.getIds().getValuesCount());
            builder.setLimit((int) Math.min(effectiveLimit, maxLimit));
        }

        return Optional.of(builder.build());
    }

    private static final class UnsupportedFilterException extends IllegalArgumentException {
        private UnsupportedFilterException(String message) {
            super(message);
        }
    }

    private static List<?> readList(String key, Object value) {
        if (!(value instanceof List<?> list)) {
            throw new IllegalArgumentException("'%s' must be an array.".formatted(key));
        }
        return list;
    }

    private static Set<String> readStrings(String key, Object value) {
        Set<String> result = new LinkedHashSet<>();
        for (Object it : readList(key, value)) {
            if (!(it instanceof String string)) {
                throw new IllegalArgumentException("'%s' must contain strings only.".formatted(key));
            }
            result.add(string);
        }
        return result;
    }

    private static Set<String> readHexValues(String key, Object value) {
        Set<String> result = readStrings(key, value);
        for (String it : result) {
            if (!HEX_64_PATTERN.matcher(it).matches()) {
                throw new IllegalArgumentException("'%s' must contain 64-character lowercase hex values only.".formatted(key));
            }
        }
        return result;
    }

    private static Set<Integer> readKinds(String key, Object value) {
        Set<Integer> result = new LinkedHashSet<>();
        for (Object it : readList(key, value)) {
            long kind = readNonNegativeLong(key, it);
            if (kind > MAX_KIND) {
                throw new IllegalArgumentException("'%s' must contain integers between 0 and %d only.".formatted(key, MAX_KIND));
            }
            result.add((int) kind);
        }
        return result;
    }

    private static long readNonNegativeLong(String key, Object value) {
        long result = switch (value) {
            case Integer it -> it;
            case Long it -> it;
            case BigInteger it when it.signum() >= 0 -> toLongExact(key, it);
            // integral floating point numbers (e.g. `1.0` or `1e3`) are tolerated, like other relays do
            case BigDecimal it when it.signum() >= 0 && isIntegral(it) -> {
                // checked before converting: huge exponents (e.g. `1e999999999`) must not be expanded
                if (it.signum() == 0) {
                    yield 0L;
                }
                if (it.precision() - it.scale() > 19) {
                    throw new IllegalArgumentException("'%s' is too large.".formatted(key));
                }
                yield toLongExact(key, it.toBigIntegerExact());
            }
            case null, default -> -1L;
        };
        if (result < 0) {
            throw new IllegalArgumentException("'%s' must be a non-negative integer.".formatted(key));
        }
        return result;
    }

    private static boolean isIntegral(BigDecimal value) {
        return value.signum() == 0 || value.scale() <= 0 || value.stripTrailingZeros().scale() <= 0;
    }


    private static long toLongExact(String key, BigInteger value) {
        if (value.bitLength() > 63) {
            throw new IllegalArgumentException("'%s' is too large.".formatted(key));
        }
        return value.longValue();
    }
}
