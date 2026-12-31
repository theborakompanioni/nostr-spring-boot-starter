package org.tbk.nostr.relay.request;

import org.tbk.nostr.proto.CountRequest;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.proto.ReqRequest;
import org.tbk.nostr.proto.Request;
import org.tbk.nostr.proto.TagFilter;
import org.tbk.nostr.proto.json.InvalidMessageException;
import org.tbk.nostr.proto.json.JsonReader;
import org.tbk.nostr.proto.json.Nip01Validator;

import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Reads messages from clients and applies the filter semantics of NIP-01 to {@code REQ} and {@code COUNT} messages.
 *
 * <p>Messages are read with {@link JsonReader} and checked with {@link Nip01Validator}. Filters are normalized,
 * so that all following components can rely on the following:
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
 *     <li>{@code since} and {@code until} are not negative: values that exceed 63 bits are clamped.</li>
 *     <li>Tag filters have single-letter names (a-z, A-Z): others are refused with an {@code unsupported:}
 *     prefix.</li>
 * </ul>
 *
 * <p>The event id of {@code EVENT} and {@code AUTH} messages must be a 64-character lowercase hex string (as other ids
 * must not be sent back, e.g. in {@code OK} messages).
 *
 * <p>Messages violating the protocol are rejected with an {@link InvalidRequestException}, which carries the
 * subscription id or event id only if it can be sent back. Messages that cannot be read at all (e.g. malformed JSON), and
 * events without a readable id, are rejected with the {@link InvalidMessageException} of {@link JsonReader}.
 */
public class NostrRequestReader {
    private static final Pattern HEX_64_PATTERN = Pattern.compile("^[0-9a-f]{64}$");
    private static final Pattern TAG_FILTER_NAME_PATTERN = Pattern.compile("^[a-zA-Z]$");

    /**
     * The maximum length of subscription ids (NIP-01: "an arbitrary, non-empty string of max length 64 chars").
     */
    public static final int MAX_SUBSCRIPTION_ID_LENGTH = 64;
    private static final int EVENT_ID_BYTES = 32;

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
        Request request;
        try {
            request = JsonReader.fromJson(message, Request.newBuilder());
            if (!request.hasEvent() && !request.hasAuth()) {
                Nip01Validator.requireValid(request);
            }
        } catch (InvalidMessageException e) {
            throw invalidRequest(e);
        }
        return switch (request.getKindCase()) {
            case REQ -> {
                ReqRequest req = request.getReq();
                yield Request.newBuilder()
                        .setReq(ReqRequest.newBuilder()
                                .setId(req.getId())
                                .addAllFilters(normalizeAll(req.getFiltersList(), "REQ", req.getId())))
                        .build();
            }
            case COUNT -> {
                CountRequest count = request.getCount();
                yield Request.newBuilder()
                        .setCount(CountRequest.newBuilder()
                                .setId(count.getId())
                                .addAllFilters(normalizeAll(count.getFiltersList(), "COUNT", count.getId())))
                        .build();
            }
            // all other properties of events are checked by event validators
            case EVENT -> requireCanonicalEventId(request, request.getEvent().getEvent(), "EVENT");
            case AUTH -> requireCanonicalEventId(request, request.getAuth().getEvent(), "AUTH");
            default -> request;
        };
    }

    /**
     * Lets the error be answered with {@code CLOSED} or {@code OK} (instead of a {@code NOTICE}) if the subscription id
     * or event id of the message can be sent back.
     */
    private static RuntimeException invalidRequest(InvalidMessageException e) {
        String reason = "invalid: " + e.getMessage();
        String type = e.getType().orElse("");
        return switch (type) {
            // the id is untrusted input of any length
            case "REQ", "COUNT" -> new InvalidRequestException(reason, type, e.getSubscriptionId()
                    .filter(it -> !it.isEmpty() && it.length() <= MAX_SUBSCRIPTION_ID_LENGTH)
                    .orElse(null), e);
            // without the id: there is no subscription to end with a CLOSED message
            case "CLOSE" -> new InvalidRequestException(reason, type, null, e);
            // NIP-01 and NIP-42: an OK is possible, if the id can be sent back
            case "EVENT", "AUTH" -> e.getEventId()
                    .<RuntimeException>map(it -> new InvalidRequestException(reason, type, null, it, e))
                    .orElse(e);
            default -> e;
        };
    }

    // JsonReader accepts lowercase hex only, but of any length
    private static Request requireCanonicalEventId(Request request, Event event, String type) {
        if (event.getId().size() != EVENT_ID_BYTES) {
            // without the id, as it must not be sent back
            throw new InvalidRequestException("invalid: Event id must be a 64-character lowercase hex string.", type, null);
        }
        return request;
    }

    private List<Filter> normalizeAll(List<Filter> filters, String type, String subscriptionId) {
        for (Filter filter : filters) {
            for (TagFilter tag : filter.getTagsList()) {
                checkTagFilter(tag, type, subscriptionId);
            }
        }
        return filters.stream()
                .map(it -> normalize(it, "REQ".equals(type)))
                .flatMap(Optional::stream)
                .toList();
    }

    private static void checkTagFilter(TagFilter tag, String type, String subscriptionId) {
        String name = tag.getName();
        if (!TAG_FILTER_NAME_PATTERN.matcher(name).matches()) {
            // ignoring it would match more events than requested (NIP-01 defines single letters only)
            throw new InvalidRequestException("unsupported: Tag filters must be a single letter (a-z, A-Z).", type, subscriptionId);
        }
        if (("e".equals(name) || "p".equals(name))
            && !tag.getValuesList().stream().allMatch(it -> HEX_64_PATTERN.matcher(it).matches())) {
            throw new InvalidRequestException("invalid: '#%s' must contain 64-character lowercase hex values only.".formatted(name), type, subscriptionId);
        }
    }

    private Optional<Filter> normalize(Filter filter, boolean applyLimit) {
        long since = clampToLong(filter.getSince());
        long until = clampToLong(filter.getUntil());

        boolean matchesNothing = filter.hasIds() && filter.getIds().getValuesCount() == 0
                                 || filter.hasAuthors() && filter.getAuthors().getValuesCount() == 0
                                 || filter.hasKinds() && filter.getKinds().getValuesCount() == 0
                                 || filter.getTagsList().stream().anyMatch(it -> it.getValuesCount() == 0)
                                 // events with `created_at` 0 are not accepted, i.e. `until: 0` cannot match any event
                                 || filter.hasUntil() && until == 0L
                                 || filter.hasSince() && filter.hasUntil() && since > until;
        if (matchesNothing) {
            return Optional.empty();
        }

        Filter.Builder builder = filter.toBuilder();
        if (filter.hasSince()) {
            builder.setSince(since);
        }
        if (filter.hasUntil()) {
            builder.setUntil(until);
        }
        if (applyLimit) {
            // filters without limit, but with ids, should not be truncated by the default limit
            long limit = filter.hasLimit()
                    ? Integer.toUnsignedLong(filter.getLimit())
                    : Math.max(defaultLimit, filter.getIds().getValuesCount());
            builder.setLimit((int) Math.min(limit, maxLimit));
        } else {
            builder.clearLimit();
        }
        return Optional.of(builder.build());
    }

    /**
     * @param value an unsigned value
     */
    private static long clampToLong(long value) {
        return value < 0 ? Long.MAX_VALUE : value;
    }
}
