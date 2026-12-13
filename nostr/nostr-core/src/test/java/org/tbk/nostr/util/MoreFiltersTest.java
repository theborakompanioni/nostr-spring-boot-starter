package org.tbk.nostr.util;


import org.junit.jupiter.api.Test;
import org.tbk.nostr.identity.Signer;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.nips.Nip1;
import org.tbk.nostr.nips.Nip10;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.proto.IdList;
import org.tbk.nostr.proto.KindList;
import org.tbk.nostr.proto.TagFilter;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiPredicate;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.is;

class MoreFiltersTest {
    private static final Signer testSigner0 = SimpleSigner.fromPrivateKeyHex("958c7ed568943914f3763e1034883710d8d33eb2ad20b41b0db7babff50a238e");
    private static final Signer testSigner1 = SimpleSigner.random();

    @Test
    void itShouldMatchNothingWithEmptyLists() {
        Event event = MoreEvents.finalize(testSigner0, Nip1.createTextNote(testSigner0.getPublicKey(), "GM"));

        // absent lists do not restrict the filter
        assertThat(MoreFilters.matches(event, Filter.newBuilder().build()), is(true));

        // present but empty lists match no event (like go-nostr and nostr-tools)
        assertThat(MoreFilters.matches(event, Filter.newBuilder().setIds(IdList.getDefaultInstance()).build()), is(false));
        assertThat(MoreFilters.matches(event, Filter.newBuilder().setAuthors(IdList.getDefaultInstance()).build()), is(false));
        assertThat(MoreFilters.matches(event, Filter.newBuilder().setKinds(KindList.getDefaultInstance()).build()), is(false));
    }

    @Test
    void itShouldNotMatchEvent0() {
        Event event0 = MoreEvents.finalize(testSigner0, Nip1.createTextNote(testSigner0.getPublicKey(), "GM0"));
        Event event1 = MoreEvents.finalize(testSigner1, Nip1.createTextNote(testSigner1.getPublicKey(), "GM1")
                .addTags(MoreTags.e(event0)));

        // id
        assertThat(MoreFilters.matches(event0, Filter.newBuilder()
                .setIds(IdList.newBuilder().addValues(event1.getId()))
                .build()), is(false));
        // author
        assertThat(MoreFilters.matches(event0, Filter.newBuilder()
                .setAuthors(IdList.newBuilder().addValues(event1.getPubkey()))
                .build()), is(false));
        // kind
        assertThat(MoreFilters.matches(event0, Filter.newBuilder()
                .setKinds(KindList.newBuilder().addValues(event0.getKind() + 1))
                .build()), is(false));
        // until
        assertThat(MoreFilters.matches(event0, Filter.newBuilder()
                .setUntil(event0.getCreatedAt() - 1)
                .build()), is(false));
        // since
        assertThat(MoreFilters.matches(event0, Filter.newBuilder()
                .setSince(event0.getCreatedAt() + 1)
                .build()), is(false));
        assertThat(MoreFilters.matches(event0, Filter.newBuilder()
                .setUntil(event0.getCreatedAt() - 1)
                .setSince(event0.getCreatedAt() + 1)
                .build()), is(false));
        // tags
        assertThat(MoreFilters.matches(event0, Filter.newBuilder()
                .addTags(MoreTags.filter(MoreTags.named("Z", "any")))
                .build()), is(false));

        assertThat(MoreFilters.matches(event1, Filter.newBuilder()
                .addTags(MoreTags.filter(MoreTags.e(event0, Nip10.Marker.MENTION)))
                .addTags(MoreTags.filter(MoreTags.named("Z", "any")))
                .build()), is(false));

        assertThat(MoreFilters.matches(event0, Filter.newBuilder()
                .setIds(IdList.newBuilder().addValues(event1.getId()))
                .setAuthors(IdList.newBuilder().addValues(event1.getPubkey()))
                .setUntil(event0.getCreatedAt() - 1)
                .setSince(event0.getCreatedAt() + 1)
                .build()), is(false));
    }

    @Test
    void itShouldMatchEvent0() {
        Event event0 = MoreEvents.finalize(testSigner0, Nip1.createTextNote(testSigner0.getPublicKey(), "GM0"));
        Event event1 = MoreEvents.finalize(testSigner1, Nip1.createTextNote(testSigner1.getPublicKey(), "GM1")
                .addTags(MoreTags.e(event0)));

        assertThat(MoreFilters.matches(event0, Filter.newBuilder().build()), is(true));
        // id
        assertThat(MoreFilters.matches(event0, Filter.newBuilder()
                .setIds(IdList.newBuilder().addValues(event0.getId()))
                .build()), is(true));
        // author
        assertThat(MoreFilters.matches(event0, Filter.newBuilder()
                .setAuthors(IdList.newBuilder().addValues(event0.getPubkey()))
                .build()), is(true));
        // kind
        assertThat(MoreFilters.matches(event0, Filter.newBuilder()
                .setKinds(KindList.newBuilder().addValues(event0.getKind()))
                .build()), is(true));
        // until
        assertThat(MoreFilters.matches(event0, Filter.newBuilder()
                .setUntil(event0.getCreatedAt())
                .build()), is(true));
        assertThat(MoreFilters.matches(event0, Filter.newBuilder()
                .setUntil(event0.getCreatedAt() + 1)
                .build()), is(true));
        // since
        assertThat(MoreFilters.matches(event0, Filter.newBuilder()
                .setSince(event0.getCreatedAt())
                .build()), is(true));
        assertThat(MoreFilters.matches(event0, Filter.newBuilder()
                .setSince(event0.getCreatedAt() - 1)
                .build()), is(true));
        assertThat(MoreFilters.matches(event0, Filter.newBuilder()
                .setUntil(event0.getCreatedAt())
                .setSince(event0.getCreatedAt())
                .build()), is(true));
        assertThat(MoreFilters.matches(event0, Filter.newBuilder()
                .setUntil(event0.getCreatedAt() + 1)
                .setSince(event0.getCreatedAt() - 1)
                .build()), is(true));
        // tags
        assertThat(MoreFilters.matches(event1, Filter.newBuilder()
                .addTags(MoreTags.filter(MoreTags.e(event0)))
                .build()), is(true));

        assertThat(MoreFilters.matches(event0, Filter.newBuilder()
                .setIds(IdList.newBuilder().addValues(event0.getId()))
                .setAuthors(IdList.newBuilder().addValues(event0.getPubkey()))
                .setUntil(event0.getCreatedAt() + 1)
                .setSince(event0.getCreatedAt() - 1)
                .build()), is(true));
        assertThat(MoreFilters.matches(event0, Filter.newBuilder()
                .setIds(IdList.newBuilder().addValues(event0.getId()).addValues(event1.getId()))
                .build()), is(true));
        assertThat(MoreFilters.matches(event0, Filter.newBuilder()
                .setAuthors(IdList.newBuilder().addValues(event0.getPubkey()).addValues(event1.getPubkey()))
                .build()), is(true));
    }

    @Test
    void itShouldMatchEvent1() {
        Event event0 = MoreEvents.finalize(testSigner0, Nip1.createTextNote(testSigner0.getPublicKey(), "GM0"));
        Event event1 = MoreEvents.finalize(testSigner1, Nip1.createTextNote(testSigner1.getPublicKey(), "GM1"));

        assertThat(MoreFilters.matches(event0, List.of(
                Filter.newBuilder()
                        .setIds(IdList.newBuilder().addValues(event1.getId()))
                        .build(),
                Filter.newBuilder()
                        .setIds(IdList.newBuilder().addValues(event0.getId()))
                        .build())
        ), is(true));
        assertThat(MoreFilters.matches(event0, List.of(
                Filter.newBuilder()
                        .setAuthors(IdList.newBuilder().addValues(event1.getPubkey()))
                        .build(),
                Filter.newBuilder()
                        .setAuthors(IdList.newBuilder().addValues(event0.getPubkey()))
                        .build())
        ), is(true));
        assertThat(MoreFilters.matches(event0, List.of(
                Filter.newBuilder()
                        .setIds(IdList.newBuilder().addValues(event1.getId()))
                        .build(),
                Filter.newBuilder()
                        .setAuthors(IdList.newBuilder().addValues(event0.getPubkey()))
                        .build())
        ), is(true));
        assertThat(MoreFilters.matches(event0, List.of(
                Filter.newBuilder()
                        .setIds(IdList.newBuilder().addValues(event1.getId()))
                        .build(),
                Filter.newBuilder()
                        .setKinds(KindList.newBuilder().addValues(event0.getKind()))
                        .build())
        ), is(true));
        assertThat(MoreFilters.matches(event0, List.of(
                Filter.newBuilder()
                        .setIds(IdList.newBuilder().addValues(event1.getId()))
                        .build(),
                Filter.newBuilder()
                        .setUntil(event0.getCreatedAt())
                        .build())
        ), is(true));
    }

    @Test
    void itShouldMatchEvent2Tags() {
        Event event0 = MoreEvents.finalize(testSigner0, Nip1.createTextNote(testSigner0.getPublicKey(), "GM0"));
        Event event1 = MoreEvents.finalize(testSigner1, Nip1.createTextNote(testSigner1.getPublicKey(), "GM1")
                .addTags(MoreTags.e(event0))
                .addTags(MoreTags.p(testSigner0.getPublicKey())));

        assertThat(MoreFilters.matches(event1, Filter.newBuilder()
                .addTags(MoreTags.filter(MoreTags.e(event0, Nip10.Marker.REPLY)))
                .build()), is(true));

        assertThat(MoreFilters.matches(event1, Filter.newBuilder()
                .addTags(MoreTags.filter(MoreTags.e(event0, Nip10.Marker.ROOT)))
                .build()), is(true));

        assertThat(MoreFilters.matches(event1, Filter.newBuilder()
                .addTags(MoreTags.filter(MoreTags.e(event0, Nip10.Marker.MENTION)))
                .build()), is(true));

        assertThat(MoreFilters.matches(event1, Filter.newBuilder()
                .addTags(MoreTags.filter(MoreTags.p(testSigner0.getPublicKey())))
                .build()), is(true));

        assertThat(MoreFilters.matches(event1, Filter.newBuilder()
                .addTags(MoreTags.filter(MoreTags.e(event0, Nip10.Marker.ROOT)))
                .addTags(MoreTags.filter(MoreTags.p(testSigner0.getPublicKey())))
                .build()), is(true));

        assertThat(MoreFilters.matches(event1, Filter.newBuilder()
                .addTags(MoreTags.filter(MoreTags.e(event0, Nip10.Marker.MENTION)))
                .addTags(MoreTags.filter(MoreTags.p(testSigner0.getPublicKey())))
                .build()), is(true));
    }

    @Test
    void itShouldIgnoreSearchByDefault() {
        Signer signer = SimpleSigner.random();
        Event event = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM"));

        assertThat(MoreFilters.matches(event, Filter.newBuilder().setSearch("bitcoin").build()), is(true));
        assertThat(MoreFilters.matches(event, List.of(Filter.newBuilder().setSearch("bitcoin").build())), is(true));
        assertThat(MoreFilters.matches(event, Filter.newBuilder().setKinds(KindList.newBuilder().addValues(0)).setSearch("GM").build()), is(false));
    }

    @Test
    void itShouldMatchSearchWithMatchesSearch() {
        Signer signer = SimpleSigner.random();
        Event event = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "Best Nostr apps of 2026"));

        assertThat(matchesSearch(event, Filter.newBuilder().setSearch("nostr").build()), is(true));
        assertThat(matchesSearch(event, Filter.newBuilder().setSearch("best apps").build()), is(true));
        assertThat(matchesSearch(event, Filter.newBuilder().setSearch("BEST  NOSTR ").build()), is(true));
        // extensions are ignored
        assertThat(matchesSearch(event, Filter.newBuilder().setSearch("nostr language:en").build()), is(true));
        assertThat(matchesSearch(event, Filter.newBuilder().setSearch("include:spam").build()), is(true));

        assertThat(matchesSearch(event, Filter.newBuilder().setSearch("bitcoin").build()), is(false));
        assertThat(matchesSearch(event, Filter.newBuilder().setSearch("nostr bitcoin").build()), is(false));
        // tokens containing a colon that are not NIP-50 extensions are search terms
        assertThat(matchesSearch(event, Filter.newBuilder().setSearch("https://example.org").build()), is(false));
        assertThat(matchesSearch(event, Filter.newBuilder().setSearch("nostr:npub1test").build()), is(false));
        assertThat(matchesSearch(event, Filter.newBuilder().setKinds(KindList.newBuilder().addValues(0)).setSearch("nostr").build()), is(false));
    }

    @Test
    void itShouldMatchSearchWithGivenMatcher() {
        Signer signer = SimpleSigner.random();
        Event event = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "I was thinking of yellow mice"));
        List<String> invocations = new ArrayList<>();
        BiPredicate<Event, String> stemming = (e, search) -> {
            invocations.add(search);
            return search.equals("think");
        };

        assertThat(MoreFilters.matches(event, Filter.newBuilder().setSearch("think").build(), stemming), is(true));
        assertThat(MoreFilters.matches(event, Filter.newBuilder().setSearch("thinking").build(), stemming), is(false));
        assertThat(MoreFilters.matches(event, List.of(
                Filter.newBuilder().setSearch("thinking").build(),
                Filter.newBuilder().setSearch("think").build()
        ), stemming), is(true));
        assertThat(invocations, contains("think", "thinking", "thinking", "think"));

        // only invoked for filters with a search query, after all other conditions have matched
        invocations.clear();
        assertThat(MoreFilters.matches(event, Filter.newBuilder().build(), stemming), is(true));
        assertThat(MoreFilters.matches(event, Filter.newBuilder().setKinds(KindList.newBuilder().addValues(0)).setSearch("think").build(), stemming), is(false));
        assertThat(MoreFilters.matches(event, Filter.newBuilder()
                .addTags(TagFilter.newBuilder().setName("t").addValues("nostr").build())
                .setSearch("think")
                .build(), stemming), is(false));
        assertThat(invocations, is(empty()));
    }

    @Test
    void itShouldNotMatchEmptyTagFilter() {
        Signer signer = SimpleSigner.random();
        Event event = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM")
                .addTags(MoreTags.named("t", "nostr")));

        assertThat(MoreFilters.matches(event, Filter.newBuilder()
                .addTags(TagFilter.newBuilder().setName("t").build())
                .build()), is(false));
    }

    private static boolean matchesSearch(Event event, Filter filter) {
        return MoreFilters.matches(event, filter, MoreFilters::matchesSearch);
    }
}
