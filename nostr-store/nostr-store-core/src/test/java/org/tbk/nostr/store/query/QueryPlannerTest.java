package org.tbk.nostr.store.query;

import org.junit.jupiter.api.Test;
import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.store.UnsupportedFilterException;
import org.tbk.nostr.store.codec.TagKeys;
import org.tbk.nostr.store.spi.Range;
import org.tbk.nostr.store.spi.RangeQuery.Driver;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.tbk.nostr.store.testing.TestEvents.filter;
import static org.tbk.nostr.store.testing.TestEvents.ids;
import static org.tbk.nostr.store.testing.TestEvents.kinds;
import static org.tbk.nostr.store.testing.TestEvents.pubkey;
import static org.tbk.nostr.store.testing.TestEvents.tagFilter;

class QueryPlannerTest {
    private final QueryPlanner planner = new QueryPlanner(500, 100, 20);

    private QueryPlan.Ranges ranges(Filter.Builder filter) {
        QueryPlan plan = planner.plan(filter.build());
        assertThat(plan).isInstanceOf(QueryPlan.Ranges.class);
        return (QueryPlan.Ranges) plan;
    }

    private void assertEmpty(Filter.Builder filter) {
        assertThat(planner.plan(filter.build())).isInstanceOf(QueryPlan.Empty.class);
    }

    @Test
    void itShouldMatchNothingOnEmptyLists() {
        assertEmpty(filter().setIds(ids()));
        assertEmpty(filter().setAuthors(ids()));
        assertEmpty(filter().setKinds(kinds()));
        assertEmpty(filter().addTags(tagFilter("e")));
        assertEmpty(filter().setAuthors(ids(pubkey())).addTags(tagFilter("p", "x")).addTags(tagFilter("e")));
        assertEmpty(filter().setLimit(0));
        // values that no event can have
        assertEmpty(filter().setAuthors(ids(new byte[31])));
        assertEmpty(filter().setIds(ids(new byte[33])));
        assertEmpty(filter().setKinds(kinds(65_536, -1)));
        assertEmpty(filter().setSince(10).setUntil(9));
    }

    @Test
    void itShouldLookUpIds() {
        byte[] id = pubkey();
        QueryPlan plan = planner.plan(filter().setIds(ids(id, id, pubkey())).setAuthors(ids(pubkey())).setKinds(kinds(1))
                .addTags(tagFilter("e", "x")).setLimit(1).build());

        assertThat(plan).isInstanceOf(QueryPlan.Ids.class);
        QueryPlan.Ids ids = (QueryPlan.Ids) plan;
        assertThat(ids.ids()).hasSize(2);
        assertThat(ids.limit()).isEqualTo(1);
    }

    @Test
    void itShouldDriveFromTheTagFilterWithTheFewestValues() {
        byte[] author = pubkey();
        QueryPlan.Ranges plan = ranges(filter().setAuthors(ids(author)).setKinds(kinds(7, 1, 7))
                .addTags(tagFilter("p", "a", "b", "c")).addTags(tagFilter("e", "x", "y", "x")).addTags(tagFilter("t", "1", "2", "3")));

        assertThat(plan.driver()).isEqualTo(Driver.TAG);
        assertThat(plan.keys()).containsExactly(TagKeys.tagKey('e', "x"), TagKeys.tagKey('e', "y"));
        assertThat(plan.kinds()).containsExactly(1, 7);
        assertThat(plan.tagProbes()).hasSize(2);
        assertThat(plan.tagProbes().getFirst()).hasSize(3).contains(TagKeys.tagKey('p', "a"));
        assertThat(plan.authors()).containsExactly(author);
        assertThat(plan.ranges()).extracting(Range::kind).containsExactly(1, 7, 1, 7);
        assertThat(plan.needsKindEnumeration()).isFalse();
    }

    @Test
    void itShouldEnumerateKindsIfNoneAreNamed() {
        assertThat(ranges(filter().addTags(tagFilter("p", "a"))).needsKindEnumeration()).isTrue();
        assertThat(ranges(filter().setAuthors(ids(pubkey()))).needsKindEnumeration()).isTrue();
        assertThat(ranges(filter()).needsKindEnumeration()).isFalse();
        assertThatThrownBy(() -> ranges(filter().setAuthors(ids(pubkey()))).ranges()).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void itShouldDriveFromAuthorsThenKindsThenTime() {
        byte[] a = pubkey();
        byte[] b = pubkey();
        QueryPlan.Ranges authors = ranges(filter().setAuthors(ids(a, b, a)).setKinds(kinds(0, 3)).setSince(5).setUntil(9).setLimit(7));
        assertThat(authors.driver()).isEqualTo(Driver.AUTHOR);
        assertThat(authors.ranges()).hasSize(4);
        assertThat(authors.authors()).isNull();
        assertThat(List.of(authors.since(), authors.until(), (long) authors.limit())).containsExactly(5L, 9L, 7L);

        QueryPlan.Ranges kinds = ranges(filter().setKinds(kinds(1, 6)));
        assertThat(kinds.driver()).isEqualTo(Driver.KIND);
        assertThat(kinds.ranges()).extracting(Range::kind).containsExactly(1, 6);
        assertThat(kinds.ranges()).extracting(Range::key).containsOnlyNulls();

        QueryPlan.Ranges time = ranges(filter());
        assertThat(time.driver()).isEqualTo(Driver.TIME);
        assertThat(time.ranges()).isEmpty();
        assertThat(List.of(time.since(), time.until(), (long) time.limit())).containsExactly(0L, Long.MAX_VALUE, 100L);
    }

    @Test
    void itShouldClampTheLimit() {
        assertThat(ranges(filter().setLimit(501)).limit()).isEqualTo(500);
        assertThat(ranges(filter().setLimit(3)).limit()).isEqualTo(3);
        assertThat(ranges(filter()).limit()).isEqualTo(100);
    }

    @Test
    void itShouldReadTimestampsAsUnsigned() {
        assertEmpty(filter().setSince(-1));
        assertThat(ranges(filter().setUntil(-1)).until()).isEqualTo(Long.MAX_VALUE);
    }

    @Test
    void itShouldRefuseTooManyRanges() {
        byte[][] authors = new byte[7][];
        for (int i = 0; i < authors.length; i++) {
            authors[i] = pubkey();
        }
        assertThat(ranges(filter().setAuthors(ids(authors)).setKinds(kinds(1, 2))).ranges()).hasSize(14);
        assertThatThrownBy(() -> planner.plan(filter().setAuthors(ids(authors)).setKinds(kinds(1, 2, 3)).build()))
                .isInstanceOf(UnsupportedFilterException.class).hasMessageContaining("21");
        assertThatThrownBy(() -> planner.requireRanges(21)).isInstanceOf(UnsupportedFilterException.class);

        String[] values = new String[21];
        for (int i = 0; i < values.length; i++) {
            values[i] = "v" + i;
        }
        assertThatThrownBy(() -> planner.plan(filter().addTags(tagFilter("t", values)).build()))
                .isInstanceOf(UnsupportedFilterException.class);
        // the smaller tag filter drives: within the bound
        assertThat(ranges(filter().addTags(tagFilter("t", values)).addTags(tagFilter("p", "x")).setKinds(kinds(1))).ranges()).hasSize(1);
    }

    @Test
    void itShouldRefuseWhatIsNotIndexed() {
        assertThatThrownBy(() -> planner.plan(filter().setSearch("nostr").build())).isInstanceOf(UnsupportedFilterException.class);
        assertThatThrownBy(() -> planner.plan(filter().addTags(tagFilter("expiration", "1")).build()))
                .isInstanceOf(UnsupportedFilterException.class);
    }
}
