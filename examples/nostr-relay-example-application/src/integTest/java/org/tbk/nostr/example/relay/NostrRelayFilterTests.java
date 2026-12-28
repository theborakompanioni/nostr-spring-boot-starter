package org.tbk.nostr.example.relay;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.tbk.nostr.template.NostrTemplate;

abstract class NostrRelayFilterTests {

    @Autowired
    private NostrTemplate nostrTemplate;

    @Test
    void itShouldCombineMultipleTagFiltersWithAnd() {
        NostrRelayFilterTestBase.itShouldCombineMultipleTagFiltersWithAnd(nostrTemplate);
    }

    @Test
    void itShouldReturnEventsMatchingMultipleTagValuesOnlyOnce() {
        NostrRelayFilterTestBase.itShouldReturnEventsMatchingMultipleTagValuesOnlyOnce(nostrTemplate);
    }

    @Test
    void itShouldApplyKindsAndTimeToTagFilters() {
        NostrRelayFilterTestBase.itShouldApplyKindsAndTimeToTagFilters(nostrTemplate);
    }

    @Test
    void itShouldMatchNoEventsWithEmptyListsAndTagFilters() {
        NostrRelayFilterTestBase.itShouldMatchNoEventsWithEmptyListsAndTagFilters(nostrTemplate);
    }

    @Test
    void itShouldNotReturnDeletedEventsForTagFilters() {
        NostrRelayFilterTestBase.itShouldNotReturnDeletedEventsForTagFilters(nostrTemplate);
    }

    @Test
    void itShouldCombineSeveralTagFiltersWithoutLimit() {
        NostrRelayFilterTestBase.itShouldCombineSeveralTagFiltersWithoutLimit(nostrTemplate);
    }

    @Test
    void itShouldFilterByIdsAuthorsAndKinds() {
        NostrRelayFilterTestBase.itShouldFilterByIdsAuthorsAndKinds(nostrTemplate);
    }

    @Test
    void itShouldAcceptAndFindEventsWithLargeTagValues() {
        NostrRelayFilterTestBase.itShouldAcceptAndFindEventsWithLargeTagValues(nostrTemplate);
    }

    @Test
    void itShouldMatchAllEventsWithEmptyFilter() {
        NostrRelayFilterTestBase.itShouldMatchAllEventsWithEmptyFilter(nostrTemplate);
    }

    @Test
    void itShouldFindEventsByNonAsciiTagValues() {
        NostrRelayFilterTestBase.itShouldFindEventsByNonAsciiTagValues(nostrTemplate);
    }

    @Test
    void itShouldReturnLargeResultsCompletelyAndInOrder() {
        NostrRelayFilterTestBase.itShouldReturnLargeResultsCompletelyAndInOrder(nostrTemplate);
    }

    @Test
    void itShouldAnswerFiltersWithHugeTimestamps() {
        NostrRelayFilterTestBase.itShouldAnswerFiltersWithHugeTimestamps(nostrTemplate);
    }
}
