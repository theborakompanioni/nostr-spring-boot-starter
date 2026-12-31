package org.tbk.nostr.relay.request;

import com.google.protobuf.ByteString;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.proto.Request;
import org.tbk.nostr.proto.TagFilter;
import org.tbk.nostr.proto.json.InvalidMessageException;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertThrows;

class NostrRequestReaderTest {

    private static final String HEX0 = "0000000000000000000000000000000000000000000000000000000000000000";
    private static final String HEX1 = "1111111111111111111111111111111111111111111111111111111111111111";

    private final NostrRequestReader sut = new NostrRequestReader(100, 1_000);

    private Filter singleFilter(String filterJson) {
        Request request = sut.read("[\"REQ\",\"sub\",%s]".formatted(filterJson));
        assertThat(request.getReq().getFiltersList(), hasSize(1));
        return request.getReq().getFilters(0);
    }

    private int filterCount(String filtersJson) {
        return sut.read("[\"REQ\",\"sub\",%s]".formatted(filtersJson)).getReq().getFiltersCount();
    }

    private InvalidRequestException invalid(String message) {
        return assertThrows(InvalidRequestException.class, () -> sut.read(message));
    }

    @Test
    void itShouldReadReq() {
        Request request = sut.read("[\"REQ\",\"sub\",{\"ids\":[\"%s\"],\"authors\":[\"%s\"],\"kinds\":[1,7],\"#e\":[\"%s\"],\"#t\":[\"nostr\"],\"since\":1,\"until\":2,\"limit\":3,\"search\":\"GM\"}]"
                .formatted(HEX0, HEX1, HEX0));

        assertThat(request.getKindCase(), is(Request.KindCase.REQ));
        assertThat(request.getReq().getId(), is("sub"));

        Filter filter = request.getReq().getFilters(0);
        assertThat(filter.getIds().getValuesList(), contains(ByteString.fromHex(HEX0)));
        assertThat(filter.getAuthors().getValuesList(), contains(ByteString.fromHex(HEX1)));
        assertThat(filter.getKinds().getValuesList(), contains(1, 7));
        assertThat(filter.getTagsList(), containsInAnyOrder(
                TagFilter.newBuilder().setName("e").addValues(HEX0).build(),
                TagFilter.newBuilder().setName("t").addValues("nostr").build()
        ));
        assertThat(filter.getSince(), is(1L));
        assertThat(filter.getUntil(), is(2L));
        assertThat(filter.getLimit(), is(3));
        assertThat(filter.getSearch(), is("GM"));
    }

    @Test
    void itShouldReadOtherMessagesAsUsual() {
        assertThat(sut.read("[\"CLOSE\",\"sub\"]").getClose().getId(), is("sub"));
    }

    @Test
    void itShouldRejectCloseWithInvalidSubscriptionId() {
        assertThat(sut.read("[\"CLOSE\",\"%s\"]".formatted("a".repeat(64))).getClose().getId(), is("a".repeat(64)));

        for (String message : new String[]{
                "[\"CLOSE\"]",
                "[\"CLOSE\",\"\"]",
                "[\"CLOSE\",1]",
                "[\"CLOSE\",\"%s\"]".formatted("a".repeat(65))
        }) {
            InvalidRequestException e = invalid(message);
            assertThat(e.getMessage(), startsWith("invalid: "));
            assertThat(e.getType().orElseThrow(), is("CLOSE"));
            // answered with a NOTICE: there is no subscription to end with a CLOSED message
            assertThat(e.getSubscriptionId().isPresent(), is(false));
        }
    }

    @Test
    void itShouldApplyDefaultLimit() {
        assertThat(singleFilter("{}").getLimit(), is(100));
    }

    @Test
    void itShouldNotTruncateIdsWithDefaultLimit() {
        String ids = java.util.stream.IntStream.range(0, 1_500)
                .mapToObj(i -> "\"%064x\"".formatted(i))
                .collect(java.util.stream.Collectors.joining(","));
        String someIds = java.util.stream.IntStream.range(0, 150)
                .mapToObj(i -> "\"%064x\"".formatted(i))
                .collect(java.util.stream.Collectors.joining(","));

        assertThat(singleFilter("{\"ids\":[%s]}".formatted(someIds)).getLimit(), is(150));
        assertThat("clamped to max limit", singleFilter("{\"ids\":[%s]}".formatted(ids)).getLimit(), is(1_000));
        assertThat("explicit limit is kept", singleFilter("{\"ids\":[%s],\"limit\":10}".formatted(someIds)).getLimit(), is(10));
        assertThat(singleFilter("{\"ids\":[\"%s\"]}".formatted(HEX0)).getLimit(), is(100));
    }

    @Test
    void itShouldClampLimit() {
        assertThat(singleFilter("{\"limit\":1001}").getLimit(), is(1_000));
        assertThat(singleFilter("{\"limit\":4294967295}").getLimit(), is(1_000));
        assertThat(singleFilter("{\"limit\":1000}").getLimit(), is(1_000));
    }

    // limits are unsigned 32-bit integers in nostr-proto
    @Test
    void itShouldRejectLimitsThatExceed32Bits() {
        InvalidRequestException e = invalid("[\"REQ\",\"sub\",{\"limit\":4294967296}]");
        assertThat(e.getMessage(), startsWith("invalid: "));
        assertThat(e.getSubscriptionId().orElseThrow(), is("sub"));
    }

    @Test
    void itShouldKeepLimitZero() {
        Filter filter = singleFilter("{\"limit\":0}");
        assertThat(filter.hasLimit(), is(true));
        assertThat(filter.getLimit(), is(0));
    }

    @Test
    void itShouldNotApplyLimitsToCount() {
        Request request = sut.read("[\"COUNT\",\"sub\",{\"kinds\":[1]},{\"limit\":5000}]");
        assertThat(request.getKindCase(), is(Request.KindCase.COUNT));
        assertThat(request.getCount().getFiltersList(), hasSize(2));
        assertThat(request.getCount().getFilters(0).hasLimit(), is(false));
        assertThat(request.getCount().getFilters(1).hasLimit(), is(false));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"ids\":[]}",
            "{\"authors\":[]}",
            "{\"kinds\":[]}",
            "{\"#e\":[]}",
            "{\"#t\":[]}",
            "{\"kinds\":[1],\"#t\":[]}",
            "{\"until\":0}",
            "{\"since\":2,\"until\":1}",
    })
    void itShouldRemoveFiltersThatCannotMatch(String filter) {
        assertThat(filterCount(filter), is(0));
        assertThat(filterCount(filter + ",{\"kinds\":[1]}"), is(1));
    }

    @Test
    void itShouldKeepFiltersWithSinceEqualToUntil() {
        assertThat(filterCount("{\"since\":1,\"until\":1}"), is(1));
    }

    @Test
    void itShouldReadReqWithoutFilters() {
        assertThat(sut.read("[\"REQ\",\"sub\"]").getReq().getFiltersList(), is(empty()));
    }

    @Test
    void itShouldDeduplicateValues() {
        Filter filter = singleFilter("{\"ids\":[\"%s\",\"%s\"],\"kinds\":[1,1],\"#t\":[\"a\",\"a\"]}".formatted(HEX0, HEX0));
        assertThat(filter.getIds().getValuesList(), hasSize(1));
        assertThat(filter.getKinds().getValuesList(), contains(1));
        assertThat(filter.getTags(0).getValuesList(), contains("a"));
    }

    @Test
    void itShouldIgnoreUnknownAttributes() {
        Filter filter = singleFilter("{\"kinds\":[1],\"unknown\":true,\"emoji\":[\"x\"]}");
        assertThat(filter.getKinds().getValuesList(), contains(1));
        assertThat(filter.getTagsList(), is(empty()));
        assertThat("no name", singleFilter("{\"kinds\":[1],\"#\":[\"x\"]}").getTagsList(), is(empty()));
    }

    // NIP-01 defines single-letter tag filters only: others would be ignored, i.e. match more than requested
    @ParameterizedTest
    @ValueSource(strings = {"#emoji", "#alt", "#1", "#-", "#ä", "#ee", "#E1"})
    void itShouldRefuseTagFiltersOtherThanSingleLetters(String key) {
        for (String type : java.util.List.of("REQ", "COUNT")) {
            InvalidRequestException e = invalid("[\"%s\",\"sub\",{\"kinds\":[1]},{\"%s\":[\"x\"]}]".formatted(type, key));
            assertThat(e.getMessage(), is("unsupported: Tag filters must be a single letter (a-z, A-Z)."));
            assertThat(e.getType().orElseThrow(), is(type));
            assertThat(e.getSubscriptionId().orElseThrow(), is("sub"));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"ids\":[\"abcd\"]}", // prefix
            "{\"ids\":[\"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA\"]}", // uppercase
            "{\"ids\":[\"00000000000000000000000000000000000000000000000000000000000000000\"]}",
            "{\"ids\":[1]}",
            "{\"ids\":\"0000000000000000000000000000000000000000000000000000000000000000\"}",
            "{\"authors\":[\"xyz\"]}",
            "{\"#e\":[\"abcd\"]}",
            "{\"#p\":[\"abcd\"]}",
            "{\"#t\":[1]}",
            "{\"kinds\":[-1]}",
            "{\"kinds\":[65536]}",
            "{\"kinds\":[1.5]}",
            "{\"kinds\":[\"1\"]}",
            "{\"since\":-1}",
            "{\"until\":\"1\"}",
            "{\"limit\":-1}",
            "{\"limit\":1.5}",
            "{\"limit\":-1.0}",
            "{\"since\":1e30}",
            "{\"since\":1e999999999}",
            "{\"limit\":10.0000000000000001}",
            "{\"until\":1e-400}",
            "{\"kinds\":[null]}",
            "{\"search\":1}",
            "{\"since\":99999999999999999999999}",
    })
    void itShouldRejectInvalidFilters(String filter) {
        InvalidRequestException e = invalid("[\"REQ\",\"sub\",%s]".formatted(filter));
        assertThat(e.getMessage(), startsWith("invalid: "));
        assertThat(e.getType().orElseThrow(), is("REQ"));
        assertThat(e.getSubscriptionId().orElseThrow(), is("sub"));
    }

    // huge timestamps are kept as they are: events are matched against the raw values (e.g. live events)
    @Test
    void itShouldKeepHugeTimestamps() {
        Filter filter = singleFilter("{\"since\":%d,\"until\":%d}".formatted(Long.MAX_VALUE, Long.MAX_VALUE));
        assertThat(filter.getSince(), is(Long.MAX_VALUE));
        assertThat(filter.getUntil(), is(Long.MAX_VALUE));
    }

    // nostr-proto reads them as unsigned: they must not be taken for negative values
    @Test
    void itShouldClampTimestampsThatExceed63Bits() {
        for (String value : java.util.List.of("9223372036854775808", "18446744073709551615")) {
            Filter filter = singleFilter("{\"since\":%s,\"until\":%s}".formatted(value, value));
            assertThat(filter.getSince(), is(Long.MAX_VALUE));
            assertThat(filter.getUntil(), is(Long.MAX_VALUE));
        }
        assertThat(filterCount("{\"since\":18446744073709551615,\"until\":1}"), is(0));
        assertThat(filterCount("{\"since\":1,\"until\":18446744073709551615}"), is(1));
    }

    @Test
    void itShouldTreatNullLikeAbsentAttributes() {
        Filter filter = singleFilter("{\"since\":null,\"until\":null,\"limit\":null}");
        assertThat(filter.hasSince(), is(false));
        assertThat(filter.hasUntil(), is(false));
        assertThat("default limit", filter.getLimit(), is(100));

        Filter lists = singleFilter("{\"ids\":null,\"authors\":null,\"kinds\":null,\"search\":null}");
        assertThat(lists.hasIds() || lists.hasAuthors() || lists.hasKinds(), is(false));
        assertThat(lists.getSearch(), is(""));
    }

    @Test
    void itShouldReadEqualFiltersOnce() {
        assertThat(filterCount("{\"kinds\":[1]},{\"kinds\":[1]}"), is(1));
    }

    // like other relays (e.g. go-nostr, nostr-rs-relay): `null` does not request anything
    @Test
    void itShouldTreatNullTagFiltersLikeAbsentOnes() {
        Filter filter = singleFilter("{\"kinds\":[1],\"#e\":null,\"#p\":null,\"#t\":null,\"#alt\":null}");
        assertThat(filter.getKinds().getValuesList(), contains(1));
        assertThat(filter.getTagsList(), is(empty()));

        Filter withOthers = singleFilter("{\"#e\":null,\"#t\":[\"nostr\"]}");
        assertThat(withOthers.getTagsList(), contains(TagFilter.newBuilder().setName("t").addValues("nostr").build()));
    }

    @Test
    void itShouldAcceptIntegralFloatingPointNumbers() {
        Filter filter = singleFilter("{\"since\":0e999999999,\"until\":2e3,\"limit\":10.00,\"kinds\":[1.0]}");
        assertThat(filter.getSince(), is(0L));
        assertThat(filter.getUntil(), is(2000L));
        assertThat(filter.getLimit(), is(10));
        assertThat(filter.getKinds().getValuesList(), is(java.util.List.of(1)));
    }

    @Test
    void itShouldRejectNonObjectFilters() {
        InvalidRequestException e = invalid("[\"REQ\",\"sub\",[]]");
        assertThat(e.getSubscriptionId().orElseThrow(), is("sub"));
    }

    // malformed JSON: the message is not parsed a second time to find an id, i.e. it is answered with a NOTICE
    @Test
    void itShouldRejectDuplicateKeys() {
        for (String message : new String[]{
                "[\"REQ\",\"sub\",{\"kinds\":[1],\"kinds\":[2]}]",
                "[\"COUNT\",\"sub\",{\"kinds\":[1],\"kinds\":[2]}]",
                "[\"EVENT\",{\"id\":\"%s\",\"kind\":1,\"kind\":2}]".formatted(HEX0)
        }) {
            assertThrows(InvalidMessageException.class, () -> sut.read(message), message);
        }
    }

    @Test
    void itShouldRejectInvalidSubscriptionIds() {
        // ids that violate NIP-01 are not sent back, whatever else is wrong with the message
        for (String type : java.util.List.of("REQ", "COUNT")) {
            for (String id : java.util.List.of("", "x".repeat(65), "x".repeat(100_000))) {
                for (String filter : java.util.List.of("{}", "{\"kinds\":[-1]}", "{\"#alt\":[\"x\"]}")) {
                    InvalidRequestException e = invalid("[\"%s\",\"%s\",%s]".formatted(type, id, filter));
                    assertThat(e.getSubscriptionId().isPresent(), is(false));
                    assertThat(e.getType().orElseThrow(), is(type));
                    assertThat(e.getMessage(), startsWith("invalid: "));
                    assertThat(e.getMessage().length(), is(lessThan(200)));
                }
            }
        }
        assertThat(invalid("[\"REQ\",1,{}]").getSubscriptionId().isPresent(), is(false));
        assertThat(invalid("[\"COUNT\"]").getType().orElseThrow(), is("COUNT"));

        assertThat(sut.read("[\"REQ\",\"%s\",{}]".formatted("x".repeat(64))).getReq().getId(), is("x".repeat(64)));
    }

    @Test
    void itShouldRejectMalformedJson() {
        for (String message : new String[]{"[\"REQ\",\"sub\",{]", "[\"CLOSE\",\"sub\"", "[\"EVENT\",{\"id\":\"%s\"".formatted(HEX0)}) {
            assertThrows(InvalidMessageException.class, () -> sut.read(message));
        }
    }

    @Test
    void itShouldExposeEventIdOfUnreadableEvents() {
        InvalidRequestException e = invalid("[\"EVENT\",{\"id\":\"%s\",\"kind\":\"invalid\"}]".formatted(HEX0));
        assertThat(e.getEventId().orElseThrow(), is(HEX0));
        assertThat(e.getType().orElseThrow(), is("EVENT"));
    }

    // e.g. empty tags or tag values that are not strings
    @Test
    void itShouldExposeEventIdOfEventsWithMalformedTags() {
        for (String tags : java.util.List.of("[[]]", "[[\"t\",1]]", "[[\"t\",null]]", "[\"t\"]")) {
            InvalidRequestException e = invalid(("[\"EVENT\",{\"id\":\"%s\",\"pubkey\":\"%s\",\"created_at\":1,\"kind\":1,"
                                                 + "\"tags\":%s,\"content\":\"\",\"sig\":\"%s%s\"}]").formatted(HEX0, HEX1, tags, HEX0, HEX0));
            assertThat(tags, e.getEventId().orElseThrow(), is(HEX0));
            // the reason given by JsonReader (client-safe)
            assertThat(tags, e.getMessage(), startsWith("invalid: "));
            assertThat(tags, e.getMessage(), not(is("invalid: Cannot read event.")));
        }
    }

    @Test
    void itShouldReadEventsWithLowercaseHexId() {
        String event = "{\"pubkey\":\"%s\",\"created_at\":1,\"kind\":1,\"tags\":[],\"content\":\"\\\"id\\\":\\\"%s\\\"\",\"id\" : \"%s\",\"sig\":\"%s%s\"}"
                .formatted(HEX1, HEX0, "ab".repeat(32), HEX0, HEX0);
        assertThat(sut.read("[\"EVENT\",%s]".formatted(event)).getEvent().getEvent().getId(), is(ByteString.fromHex("ab".repeat(32))));
        assertThat(sut.read("[\"AUTH\",%s]".formatted(event)).getAuth().getEvent().getId(), is(ByteString.fromHex("ab".repeat(32))));
    }

    // NIP-01: ids are 64-character lowercase hex strings - others must not be sent back (e.g. in OK messages)
    @ParameterizedTest
    @ValueSource(strings = {"EVENT", "AUTH"})
    void itShouldRejectEventsWithNonCanonicalId(String type) {
        for (String id : java.util.List.of("", "ab".repeat(31), "ab".repeat(33), "ab".repeat(100_000))) {
            InvalidRequestException e = invalid("[\"%s\",{\"id\":\"%s\",\"pubkey\":\"%s\",\"created_at\":1,\"kind\":1,\"tags\":[],\"content\":\"\",\"sig\":\"%s%s\"}]"
                    .formatted(type, id, HEX1, HEX0, HEX0));
            assertThat(e.getEventId().isPresent(), is(false));
            assertThat(e.getType().orElseThrow(), is(type));
            assertThat(e.getMessage(), is("invalid: Event id must be a 64-character lowercase hex string."));
        }
    }

    // an event with such an id cannot be answered with an OK: the reason is given by JsonReader
    @ParameterizedTest
    @ValueSource(strings = {"EVENT", "AUTH"})
    void itShouldRejectUnreadableEventsWithNonCanonicalId(String type) {
        for (String id : java.util.List.of("", "xyz", "AB".repeat(32), "ab".repeat(31))) {
            String message = "[\"%s\",{\"id\":\"%s\",\"kind\":\"invalid\"}]".formatted(type, id);
            assertThrows(InvalidMessageException.class, () -> sut.read(message), id);
        }
    }

    // answered with a NOTICE that gives the reason of JsonReader
    @ParameterizedTest
    @ValueSource(strings = {"EVENT", "AUTH"})
    void itShouldRejectEventsWithoutId(String type) {
        for (String message : java.util.List.of("[\"%s\"]", "[\"%s\",1]", "[\"%s\",{}]", "[\"%s\",{\"id\":1}]", "[\"%s\",{\"id\":null}]")) {
            assertThrows(InvalidMessageException.class, () -> sut.read(message.formatted(type)), message);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"[\"EVENT\",%s]", " [ \"EVENT\" , %s ] ", "[\"\\u0045VENT\",%s]"})
    void itShouldExposeEventIdRegardlessOfNotation(String message) {
        InvalidRequestException e = invalid(message.formatted("{\"id\":\"%s\",\"kind\":\"invalid\"}".formatted(HEX0)));
        assertThat(e.getEventId().orElseThrow(), is(HEX0));
        assertThat(e.getType().orElseThrow(), is("EVENT"));
    }

    @Test
    void itShouldExposeEventIdOfEventsWithTrailingContent() {
        InvalidRequestException e = invalid(("[\"EVENT\",{\"id\":\"%s\",\"pubkey\":\"%s\",\"created_at\":1,\"kind\":1,"
                                             + "\"tags\":[],\"content\":\"\",\"sig\":\"%s%s\"}] x").formatted(HEX0, HEX1, HEX0, HEX0));
        assertThat(e.getEventId().orElseThrow(), is(HEX0));
        assertThat(e.getMessage(), startsWith("invalid: "));
    }

    // the type is read like any other JSON string: escapes must not bypass the filter semantics
    @Test
    void itShouldReadEscapedMessageTypes() {
        assertThat(sut.read("[\"\\u0052EQ\",\"sub\",{\"limit\":100000}]").getReq().getFilters(0).getLimit(), is(1_000));
        assertThat(sut.read("[\"\\u0043OUNT\",\"sub\",{\"ids\":[]}]").getCount().getFiltersCount(), is(0));
        assertThat(invalid("[\"\\u0043LOSE\",\"\"]").getType().orElseThrow(), is("CLOSE"));
    }

    // only the id of the event counts, not properties of other objects
    @Test
    void itShouldRejectNonCanonicalIdBesideOtherIdProperties() {
        String id = "ab".repeat(32);
        String message = ("[\"EVENT\",{\"id\":\"%s\",\"pubkey\":\"%s\",\"created_at\":1,\"kind\":1,\"tags\":[],"
                          + "\"content\":\"\",\"sig\":\"%s%s\",\"x\":{\"id\":\"%s\"}}]").formatted(id.toUpperCase(), HEX1, HEX0, HEX0, id);
        assertThrows(InvalidMessageException.class, () -> sut.read(message));
    }

    @Test
    void itShouldReadEventsWithEscapedId() {
        String event = "{\"\\u0069d\":\"\\u0061%s\",\"pubkey\":\"%s\",\"created_at\":1,\"kind\":1,\"tags\":[],\"content\":\"\",\"sig\":\"%s%s\"}"
                .formatted("b" + "ab".repeat(31), HEX1, HEX0, HEX0);
        assertThat(sut.read("[\"EVENT\",%s]".formatted(event)).getEvent().getEvent().getId(), is(ByteString.fromHex("ab".repeat(32))));
    }

    // NIP-42: AUTH messages are answered with OK as well
    @Test
    void itShouldExposeEventIdOfUnreadableAuthEvents() {
        InvalidRequestException e = invalid("[\"AUTH\",{\"id\":\"%s\",\"kind\":\"invalid\"}]".formatted(HEX0));
        assertThat(e.getEventId().orElseThrow(), is(HEX0));
        assertThat(e.getType().orElseThrow(), is("AUTH"));
        assertThat(e.getMessage(), startsWith("invalid: "));
    }

    @Test
    void itShouldReadEventsWithLoneSurrogates() {
        for (String content : java.util.List.of("\\ud800", "\ud800")) {
            String event = "{\"id\":\"%s\",\"pubkey\":\"%s\",\"created_at\":1,\"kind\":1,\"tags\":[],\"content\":\"%s\",\"sig\":\"%s%s\"}"
                    .formatted(HEX0, HEX1, content, HEX0, HEX0);
            assertThat(sut.read("[\"EVENT\",%s]".formatted(event)).getEvent().getEvent().getContent(), is("\ud800"));
        }
    }

    @Test
    void itShouldNotExposeInvalidEventIds() {
        assertThrows(RuntimeException.class, () -> sut.read("[\"EVENT\",{\"id\":\"abc\",\"kind\":\"invalid\"}]"));
    }

    @Test
    void itShouldValidateLimits() {
        assertThrows(IllegalArgumentException.class, () -> new NostrRequestReader(0, 1));
        assertThrows(IllegalArgumentException.class, () -> new NostrRequestReader(2, 1));
        assertThrows(IllegalArgumentException.class, () -> new NostrRequestReader(1, 0));
    }
}
