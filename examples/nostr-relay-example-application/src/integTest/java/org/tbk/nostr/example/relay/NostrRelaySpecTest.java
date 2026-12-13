package org.tbk.nostr.example.relay;

import com.google.protobuf.ByteString;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.tbk.nostr.base.EventId;
import org.tbk.nostr.base.IndexedTag;
import org.tbk.nostr.base.Kind;
import org.tbk.nostr.base.RelayUri;
import org.tbk.nostr.base.SubscriptionId;
import org.tbk.nostr.identity.Signer;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.nips.Nip1;
import org.tbk.nostr.nips.Nip13;
import org.tbk.nostr.nips.Nip42;
import org.tbk.nostr.proto.*;
import org.tbk.nostr.proto.json.JsonWriter;
import org.tbk.nostr.relay.config.NostrRelayProperties;
import org.tbk.nostr.template.NostrTemplate;
import org.tbk.nostr.util.MoreEvents;
import org.tbk.nostr.util.MoreSubscriptionIds;
import org.tbk.nostr.util.MoreTags;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(classes = NostrRelayTestConfig.class)
@ActiveProfiles({"test", "spec-test"})
class NostrRelaySpecTest {

    @Autowired
    private NostrRelayProperties relayProperties;

    @Autowired
    private NostrTemplate nostrTemplate;

    @Autowired
    private RelayUri relayUri;

    @Test
    void itShouldPublishSimpleEventSuccessfully0() {
        Signer signer = SimpleSigner.random();

        Event event = MoreEvents.createFinalizedTextNote(signer, "GM");

        OkResponse ok = nostrTemplate.send(event)
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(ok.getEventId(), is(event.getId()));
        assertThat(ok.getMessage(), is(""));
        assertThat(ok.getSuccess(), is(true));
    }

    @Test
    void itShouldPublishSimpleEventSuccessfully1WithPTags() {
        Signer signer = SimpleSigner.random();

        TagValue p0 = MoreTags.p(signer.getPublicKey());
        TagValue p1EmptyRelayUri = MoreTags.named(IndexedTag.p.name(), signer.getPublicKey().value.toHex(), "");
        TagValue p2 = MoreTags.p(signer.getPublicKey(), nostrTemplate.getRelayUri());

        Event event = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM")
                .addAllTags(List.of(p0, p1EmptyRelayUri, p2)));

        OkResponse ok = nostrTemplate.send(event)
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(ok.getEventId(), is(event.getId()));
        assertThat(ok.getMessage(), is(""));
        assertThat(ok.getSuccess(), is(true));
    }

    @Test
    void itShouldNotifyOnDuplicateEvent() {
        Signer signer = SimpleSigner.random();

        Event event = MoreEvents.createFinalizedTextNote(signer, "GM");

        OkResponse ok0 = nostrTemplate.send(event)
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(ok0.getEventId(), is(event.getId()));
        assertThat(ok0.getMessage(), is(""));
        assertThat(ok0.getSuccess(), is(true));

        OkResponse ok1 = nostrTemplate.send(event)
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(ok1.getEventId(), is(event.getId()));
        // NIP-01: duplicates are acknowledged with `true` and the "duplicate:" prefix
        assertThat(ok1.getMessage(), is("duplicate: Already have this event."));
        assertThat(ok1.getSuccess(), is(true));
    }

    @Test
    void itShouldNotifyOnInvalidEvent0Id() {
        Signer signer = SimpleSigner.random();

        Event invalidEvent = MoreEvents.createFinalizedTextNote(signer, "GM").toBuilder()
                .setContent("Changed!")
                .build();

        assertThat("sanity check", MoreEvents.hasValidSignature(invalidEvent), is(false));

        OkResponse ok = nostrTemplate.send(invalidEvent)
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(ok.getEventId(), is(invalidEvent.getId()));
        assertThat(ok.getMessage(), is("invalid: Invalid id."));
        assertThat(ok.getSuccess(), is(false));
    }

    @Test
    void itShouldNotifyOnInvalidEvent1Kind() {
        Signer signer = SimpleSigner.random();

        Event invalidEvent0 = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM0").setKind(-1));
        Event invalidEvent1 = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM1").setKind(65_536));

        List<Event> events = List.of(invalidEvent0, invalidEvent1);
        List<OkResponse> oks = nostrTemplate.send(events)
                .collectList()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(oks, hasSize(events.size()));

        for (OkResponse ok : oks) {
            assertThat(ok.getMessage(), is("invalid: Invalid kind."));
            assertThat(ok.getSuccess(), is(false));
        }
    }

    @Test
    void itShouldNotifyOnInvalidEvent2CreatedAt() {
        Signer signer = SimpleSigner.random();

        Event verifiedEvent0 = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM0")).toBuilder()
                .setCreatedAt(-1L)
                .build();

        List<Event> events = List.of(verifiedEvent0);
        List<OkResponse> oks = nostrTemplate.send(events)
                .collectList()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(oks, hasSize(events.size()));

        for (OkResponse ok : oks) {
            assertThat(ok.getMessage(), is("invalid: Invalid created timestamp."));
            assertThat(ok.getSuccess(), is(false));
        }
    }

    @Test
    void itShouldNotifyOnInvalidEvent3Sig() {
        Signer signer = SimpleSigner.random();

        Event verifiedEvent0 = MoreEvents.verifySignature(MoreEvents.createFinalizedTextNote(signer, "GM"));
        assertThat("sanity check", MoreEvents.hasValidSignature(verifiedEvent0), is(true));

        Event verifiedEvent1 = MoreEvents.verifySignature(MoreEvents.createFinalizedTextNote(signer, verifiedEvent0.getContent() + "!"));
        assertThat("sanity check", MoreEvents.hasValidSignature(verifiedEvent1), is(true));

        assertThat("sanity check - id differs", verifiedEvent1.getId(), not(is(verifiedEvent0.getId())));
        assertThat("sanity check - sig differs", verifiedEvent1.getSig(), not(is(verifiedEvent0.getSig())));

        Event invalidEvent = verifiedEvent1.toBuilder()
                .setSig(verifiedEvent0.getSig())
                .build();

        assertThat("sanity check", MoreEvents.hasValidSignature(invalidEvent), is(false));

        OkResponse ok = nostrTemplate.send(invalidEvent)
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(ok.getEventId(), is(invalidEvent.getId()));
        assertThat(ok.getMessage(), is("invalid: Invalid signature."));
        assertThat(ok.getSuccess(), is(false));
    }

    @Test
    void itShouldNotifyOnInvalidEvent4InvalidETag() {
        Signer signer = SimpleSigner.random();

        Event invalidEvent0 = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM0")
                .addTags(MoreTags.e("")));
        Event invalidEvent1 = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM1")
                .addTags(MoreTags.e("zz".repeat(32))));
        Event invalidEvent2 = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM2")
                .addTags(MoreTags.e("00".repeat(16))));
        Event invalidEvent3 = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM3")
                .addTags(MoreTags.e("zz".repeat(32)))
                .addTags(MoreTags.e("00".repeat(16))));

        List<Event> events = List.of(invalidEvent0, invalidEvent1, invalidEvent2, invalidEvent3);
        List<OkResponse> oks = nostrTemplate.send(events)
                .collectList()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(oks, hasSize(events.size()));

        for (OkResponse ok : oks) {
            assertThat(ok.getMessage(), is("invalid: Invalid tag 'e'."));
            assertThat(ok.getSuccess(), is(false));
        }
    }

    @Test
    void itShouldNotifyOnInvalidEvent4InvalidETagRelayUri() {
        Signer signer = SimpleSigner.random();

        Event event = MoreEvents.createFinalizedTextNote(signer, "GM");

        Event invalidEvent0 = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM0")
                .addTags(MoreTags.e(EventId.of(event).toHex(), "https://example.org")));

        List<Event> events = List.of(invalidEvent0);
        List<OkResponse> oks = nostrTemplate.send(events)
                .collectList()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(oks, hasSize(events.size()));

        for (OkResponse ok : oks) {
            assertThat(ok.getMessage(), is("invalid: Invalid tag 'e'."));
            assertThat(ok.getSuccess(), is(false));
        }
    }

    @Test
    void itShouldNotifyOnInvalidEvent5InvalidPTag() {
        Signer signer = SimpleSigner.random();

        Event invalidEvent0 = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM0")
                .addTags(MoreTags.p("")));
        Event invalidEvent1 = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM1")
                .addTags(MoreTags.p("zz".repeat(32))));
        Event invalidEvent2 = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM2")
                .addTags(MoreTags.p("00".repeat(16))));
        Event invalidEvent3 = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM3")
                .addTags(MoreTags.p("zz".repeat(32)))
                .addTags(MoreTags.p("00".repeat(16))));
        Event invalidEvent4 = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM4")
                .addTags(MoreTags.p("00".repeat(32))));

        List<Event> events = List.of(invalidEvent0, invalidEvent1, invalidEvent2, invalidEvent3, invalidEvent4);
        List<OkResponse> oks = nostrTemplate.send(events)
                .collectList()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(oks, hasSize(events.size()));

        for (OkResponse ok : oks) {
            assertThat(ok.getMessage(), is("invalid: Invalid tag 'p'."));
            assertThat(ok.getSuccess(), is(false));
        }
    }

    @Test
    void itShouldNotifyOnInvalidEvent5InvalidPTagRelayUri() {
        Signer signer = SimpleSigner.random();

        Event invalidEvent0 = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM0")
                .addTags(MoreTags.p(signer.getPublicKey().value.toHex(), "https://example.org")));

        List<Event> events = List.of(invalidEvent0);
        List<OkResponse> oks = nostrTemplate.send(events)
                .collectList()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(oks, hasSize(events.size()));

        for (OkResponse ok : oks) {
            assertThat(ok.getMessage(), is("invalid: Invalid tag 'p'."));
            assertThat(ok.getSuccess(), is(false));
        }
    }

    @Test
    void itShouldNotifyOnInvalidEvent6InvalidATag() {
        Signer signer = SimpleSigner.random();

        Event invalidEvent0 = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM0")
                .addTags(MoreTags.a("")));
        Event invalidEvent1 = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM1")
                .addTags(MoreTags.a(Kind.minValue() - 1, signer.getPublicKey())));
        Event invalidEvent2 = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM2")
                .addTags(MoreTags.a(Kind.maxValue() + 1, signer.getPublicKey())));
        Event invalidEvent3 = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM3")
                .addTags(MoreTags.a("", signer.getPublicKey().value.toHex())));
        Event invalidEvent4 = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM4")
                .addTags(MoreTags.a("NaN", signer.getPublicKey().value.toHex())));
        Event invalidEvent5 = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM5")
                .addTags(MoreTags.a(":")));

        List<Event> events0 = List.of(invalidEvent0, invalidEvent1, invalidEvent2, invalidEvent3, invalidEvent4, invalidEvent5);
        List<OkResponse> oks0 = nostrTemplate.send(events0)
                .collectList()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(oks0, hasSize(events0.size()));

        for (OkResponse ok : oks0) {
            assertThat(ok.getMessage(), is("invalid: Invalid tag 'a'."));
            assertThat(ok.getSuccess(), is(false));
        }

        Event invalidEvent6 = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM6")
                .addTags(MoreTags.a("%d:%s".formatted(1, "00".repeat(32)))));

        List<Event> events1 = List.of(invalidEvent6);
        List<OkResponse> oks1 = nostrTemplate.send(events1)
                .collectList()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(oks1, hasSize(events1.size()));

        for (OkResponse ok : oks1) {
            assertThat(ok.getMessage(), is("invalid: Invalid pubkey in tag 'a'."));
            assertThat(ok.getSuccess(), is(false));
        }
    }

    @Test
    void itShouldNotifyOnInvalidEvent6InvalidATagRelayUri() {
        Signer signer = SimpleSigner.random();

        Event invalidEvent0 = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM0")
                .addTags(MoreTags.a("%d:%s:%s".formatted(1, signer.getPublicKey().value.toHex(), ""), "https://example.org")));

        List<Event> events = List.of(invalidEvent0);
        List<OkResponse> oks = nostrTemplate.send(events)
                .collectList()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(oks, hasSize(events.size()));

        for (OkResponse ok : oks) {
            assertThat(ok.getMessage(), is("invalid: Invalid tag 'a'."));
            assertThat(ok.getSuccess(), is(false));
        }
    }

    @Test
    void itShouldAcceptArbitraryKTagValues() {
        Signer signer = SimpleSigner.random();

        Event invalidEvent0 = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM0")
                .addTags(MoreTags.k(Kind.minValue() - 1)));
        Event invalidEvent1 = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM1")
                .addTags(MoreTags.k(Kind.maxValue() + 1)));
        Event invalidEvent2 = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM2")
                .addTags(MoreTags.named(IndexedTag.k.name(), "")));
        Event invalidEvent3 = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM3")
                .addTags(MoreTags.named(IndexedTag.k.name(), "invalid")));

        List<Event> events = List.of(invalidEvent0, invalidEvent1, invalidEvent2, invalidEvent3);
        List<OkResponse> oks = nostrTemplate.send(events)
                .collectList()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(oks, hasSize(events.size()));

        // `k` tags are not restricted to (valid) kinds, e.g. NIP-22 and NIP-73 use values like "web" or "isbn"
        for (OkResponse ok : oks) {
            assertThat(ok.getMessage(), is(""));
            assertThat(ok.getSuccess(), is(true));
        }
    }

    @Test
    void itShouldNotifyOnInvalidEvent8InvalidTagName() {
        Signer signer = SimpleSigner.random();

        Event invalidEvent0 = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM0")
                .addTags(TagValue.newBuilder().build()));
        Event invalidEvent1 = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM1")
                .addTags(MoreTags.named("")));
        Event invalidEvent2 = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM2")
                .addTags(MoreTags.named("", "test")));
        Event invalidEvent3 = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM3")
                .addTags(MoreTags.named("0".repeat(257))));

        List<Event> events = List.of(invalidEvent0, invalidEvent1, invalidEvent2, invalidEvent3);
        List<OkResponse> oks = nostrTemplate.send(events)
                .collectList()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(oks, hasSize(events.size()));

        for (OkResponse ok : oks) {
            assertThat(ok.getMessage(), is("invalid: Invalid tag name."));
            assertThat(ok.getSuccess(), is(false));
        }
    }

    @Test
    void itShouldNotifyOnInvalidEvent9CreatedAtLessThanLowerLimit() {
        assertThat("sanity check", relayProperties.getCreatedAtLowerLimit(), is(notNullValue()));

        Signer signer = SimpleSigner.random();

        Event invalidEvent0 = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM0")
                .setCreatedAt(1));

        OkResponse ok0 = nostrTemplate.send(invalidEvent0)
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        String expectedMessage = "invalid: 'created_at' timestamp %d is less than lower limit %d.".formatted(
                invalidEvent0.getCreatedAt(),
                relayProperties.getCreatedAtLowerLimit()
        );
        assertThat(ok0.getMessage(), is(expectedMessage));
        assertThat(ok0.getSuccess(), is(false));
    }

    @Test
    void itShouldNotifyOnInvalidEvent10CreatedAtGreaterThanUpperLimit() {
        assertThat("sanity check", relayProperties.getCreatedAtUpperLimit(), is(notNullValue()));

        Signer signer = SimpleSigner.random();

        Event invalidEvent0 = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM")
                .setCreatedAt(Long.MAX_VALUE));

        OkResponse ok0 = nostrTemplate.send(invalidEvent0)
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        String expectedMessage = "invalid: 'created_at' timestamp %d is greater than upper limit %d.".formatted(
                invalidEvent0.getCreatedAt(),
                relayProperties.getCreatedAtUpperLimit()
        );
        assertThat(ok0.getMessage(), is(expectedMessage));
        assertThat(ok0.getSuccess(), is(false));
    }

    @Test
    void itShouldFetchEventByIdSuccessfully0() {
        Signer signer = SimpleSigner.random();

        Event eventMatching = MoreEvents.createFinalizedTextNote(signer, "GM0");
        Event eventNonMatching = MoreEvents.createFinalizedTextNote(signer, "GM1");

        List<Event> events = List.of(eventMatching, eventNonMatching);
        List<OkResponse> oks = nostrTemplate.send(events)
                .collectList()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();
        assertThat(oks.stream().filter(OkResponse::getSuccess).count(), is((long) events.size()));

        Event fetchedEvent0 = nostrTemplate.fetchEventById(EventId.of(eventMatching))
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();
        assertThat(fetchedEvent0, is(eventMatching));
    }

    @Test
    void itShouldFetchEventByIdSuccessfully1Verify() {
        Signer signer = SimpleSigner.random();

        Event event0 = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM0")
                .addTags(MoreTags.named("e", "00".repeat(32)))
                .addTags(MoreTags.named("e", "00".repeat(32)))
                .addTags(MoreTags.named("a", "%d:%s".formatted(Kind.maxValue(), signer.getPublicKey().value.toHex())))
                .addTags(MoreTags.named("any", "1"))
                .addTags(MoreTags.named("any", "2"))
                .addTags(MoreTags.named("any", "3"))
                .addTags(MoreTags.named("z", "1"))
                .addTags(MoreTags.named("Z", "2"))
                .addTags(MoreTags.named("z", "1"))
                .addTags(MoreTags.named("Z", "2"))
                .addTags(MoreTags.named("s")));

        OkResponse ok0 = nostrTemplate.send(event0)
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();
        assertThat(ok0.getEventId(), is(event0.getId()));
        assertThat(ok0.getSuccess(), is(true));

        Event fetchedEvent0 = nostrTemplate.fetchEventById(EventId.of(event0))
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();
        assertThat(fetchedEvent0, is(event0));
        assertThat(MoreEvents.hasValidSignature(fetchedEvent0), is(true));
    }

    @Test
    void itShouldFetchEventByAuthorSuccessfully0() {
        Signer signer0 = SimpleSigner.random();
        Signer signer1 = SimpleSigner.random();

        Event eventMatching = MoreEvents.createFinalizedTextNote(signer0, "GM");
        Event eventNonMatching = MoreEvents.createFinalizedTextNote(signer1, "GM");

        List<Event> events = List.of(eventMatching, eventNonMatching);
        List<OkResponse> oks = nostrTemplate.send(events)
                .collectList()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();
        assertThat(oks.stream().filter(OkResponse::getSuccess).count(), is((long) events.size()));

        List<Event> fetchedEvents = nostrTemplate.fetchEventsByAuthor(signer0.getPublicKey())
                .collectList()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(fetchedEvents, hasSize(1));
        assertThat(fetchedEvents.getFirst(), is(eventMatching));
    }

    @Test
    void itShouldFetchEventByTagSuccessfully0() {
        Signer signer0 = SimpleSigner.random();
        Signer signer1 = SimpleSigner.random();

        Event eventMatching = MoreEvents.finalize(signer0, Nip1.createTextNote(signer0.getPublicKey(), "GM")
                .addTags(MoreTags.p(signer0.getPublicKey())));
        Event eventNonMatching0 = MoreEvents.finalize(signer1, Nip1.createTextNote(signer1.getPublicKey(), "GM")
                .addTags(MoreTags.p(signer1.getPublicKey())));
        Event eventNonMatching1EmptyTags = MoreEvents.finalize(signer0, Nip1.createTextNote(signer1.getPublicKey(), "GM"));

        List<Event> events = List.of(eventMatching, eventNonMatching0, eventNonMatching1EmptyTags);
        List<OkResponse> oks = nostrTemplate.send(events)
                .collectList()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();
        assertThat(oks.stream().filter(OkResponse::getSuccess).count(), is((long) events.size()));

        List<Event> fetchedEvents = nostrTemplate.fetchEvents(
                        ReqRequest.newBuilder()
                                .setId(MoreSubscriptionIds.random().getId())
                                .addFilters(Filter.newBuilder()
                                        .addTags(MoreTags.filter(MoreTags.p(signer0.getPublicKey())))
                                        .build())
                                .build()
                )
                .collectList()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(fetchedEvents, hasSize(1));
        assertThat(fetchedEvents.getFirst(), is(eventMatching));
    }

    @Test
    void itShouldFetchEventsByKindSuccessfully0() {
        Signer signer = SimpleSigner.random();

        int kind0 = Kind.maxValue() - 1;
        int kind1 = Kind.maxValue();

        Event eventMatching = MoreEvents.finalize(signer, MoreEvents.withEventId(Event.newBuilder()
                .setCreatedAt(Instant.now().getEpochSecond())
                .setPubkey(ByteString.fromHex(signer.getPublicKey().value.toHex()))
                .setKind(kind0)
                .setContent("GM")));

        Event eventNonMatching = MoreEvents.finalize(signer, MoreEvents.withEventId(eventMatching.toBuilder()
                .setKind(kind1)));

        List<Event> events = List.of(eventMatching, eventNonMatching);
        List<OkResponse> oks = nostrTemplate.send(events)
                .collectList()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();
        assertThat(oks.stream().filter(OkResponse::getSuccess).count(), is((long) events.size()));

        List<Event> fetchedEvents = nostrTemplate.fetchEvents(ReqRequest.newBuilder()
                        .setId(MoreSubscriptionIds.random().getId())
                        .addFilters(Filter.newBuilder()
                                .setIds(IdList.newBuilder().addAllValues(events.stream()
                                        .map(Event::getId)
                                        .toList()))
                                .setKinds(KindList.newBuilder().addValues(kind0))
                                .build())
                        .build())
                .collectList()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(fetchedEvents, hasSize(1));
        assertThat(fetchedEvents.getFirst(), is(eventMatching));
    }

    @Test
    void itShouldFetchEventsWithSinceSuccessfully0() {
        Signer signer = SimpleSigner.random();

        Instant now = Instant.now();

        Event eventMatching = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM")
                .setCreatedAt(now.getEpochSecond()));

        Event eventNonMatching = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM")
                .setCreatedAt(now.minusSeconds(1).getEpochSecond()));

        List<Event> events = List.of(eventMatching, eventNonMatching);
        List<OkResponse> oks = nostrTemplate.send(events)
                .collectList()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();
        assertThat(oks.stream().filter(OkResponse::getSuccess).count(), is((long) events.size()));

        List<Event> fetchedEvents = nostrTemplate.fetchEvents(ReqRequest.newBuilder()
                        .setId(MoreSubscriptionIds.random().getId())
                        .addFilters(Filter.newBuilder()
                                .setIds(IdList.newBuilder().addAllValues(events.stream()
                                        .map(Event::getId)
                                        .toList()))
                                .setSince(now.getEpochSecond())
                                .build())
                        .build())
                .collectList()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(fetchedEvents, hasSize(1));
        assertThat(fetchedEvents.getFirst(), is(eventMatching));
    }

    @Test
    void itShouldFetchEventsWithUntilSuccessfully0() {
        Signer signer = SimpleSigner.random();

        Instant now = Instant.now();

        Event eventMatching = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM")
                .setCreatedAt(now.getEpochSecond()));

        Event eventNonMatching = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM")
                .setCreatedAt(now.plusSeconds(1).getEpochSecond()));

        List<Event> events = List.of(eventMatching, eventNonMatching);
        List<OkResponse> oks = nostrTemplate.send(events)
                .collectList()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();
        assertThat(oks.stream().filter(OkResponse::getSuccess).count(), is((long) events.size()));

        List<Event> fetchedEvents = nostrTemplate.fetchEvents(ReqRequest.newBuilder()
                        .setId(MoreSubscriptionIds.random().getId())
                        .addFilters(Filter.newBuilder()
                                .setIds(IdList.newBuilder().addAllValues(events.stream()
                                        .map(Event::getId)
                                        .toList()))
                                .setUntil(now.getEpochSecond())
                                .build())
                        .build())
                .collectList()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(fetchedEvents, hasSize(1));
        assertThat(fetchedEvents.getFirst(), is(eventMatching));
    }

    @Test
    void itShouldFetchEventsWithLimitSuccessfully0() {
        Signer signer = SimpleSigner.random();

        Event event0 = MoreEvents.createFinalizedTextNote(signer, "GM0");
        Event event1 = MoreEvents.createFinalizedTextNote(signer, "GM1");
        Event event2 = MoreEvents.createFinalizedTextNote(signer, "GM2");

        List<Event> events = List.of(event0, event1, event2);
        List<OkResponse> oks = nostrTemplate.send(events)
                .collectList()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();
        assertThat(oks.stream().filter(OkResponse::getSuccess).count(), is((long) events.size()));

        Filter eventsFilter = Filter.newBuilder()
                .setIds(IdList.newBuilder().addAllValues(events.stream()
                        .map(Event::getId)
                        .toList()))
                .build();
        List<Event> fetchedEventsAll = nostrTemplate.fetchEvents(ReqRequest.newBuilder()
                        .setId(MoreSubscriptionIds.random().getId())
                        .addFilters(eventsFilter)
                        .build())
                .collectList()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(fetchedEventsAll, hasSize(events.size()));

        int limit = events.size() - 1;
        List<Event> fetchedEventsLimited = nostrTemplate.fetchEvents(ReqRequest.newBuilder()
                        .setId(MoreSubscriptionIds.random().getId())
                        .addFilters(eventsFilter.toBuilder()
                                .setLimit(limit)
                                .build())
                        .build())
                .collectList()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(fetchedEventsLimited, hasSize(limit));
    }

    @Test
    void itShouldFetchEventsSortedSuccessfully0WithSingleFilter() {
        Signer signer = SimpleSigner.random();

        Event event0 = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM"));
        Event event1Newer = MoreEvents.finalize(signer, event0.toBuilder().setCreatedAt(event0.getCreatedAt() + 1));
        Event event2Older = MoreEvents.finalize(signer, event0.toBuilder().setCreatedAt(event0.getCreatedAt() - 1));

        List<Event> events = List.of(event0, event1Newer, event2Older);
        List<OkResponse> oks = nostrTemplate.send(events)
                .collectList()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();
        assertThat(oks.stream().filter(OkResponse::getSuccess).count(), is((long) events.size()));

        Filter eventsFilter = Filter.newBuilder()
                .setIds(IdList.newBuilder().addAllValues(events.stream()
                        .map(Event::getId)
                        .toList()))
                .build();

        List<Event> fetchedEvents = nostrTemplate.fetchEvents(ReqRequest.newBuilder()
                        .setId(MoreSubscriptionIds.random().getId())
                        .addFilters(eventsFilter)
                        .build())
                .collectList()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(fetchedEvents, hasSize(events.size()));
        assertThat(fetchedEvents.get(0), is(event1Newer));
        assertThat(fetchedEvents.get(1), is(event0));
        assertThat(fetchedEvents.get(2), is(event2Older));
    }

    @Test
    void itShouldFetchEventsSortedSuccessfully0WithMultiFilter() {
        Signer signer = SimpleSigner.random();

        Event event0 = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM"));
        Event event1Newer = MoreEvents.finalize(signer, event0.toBuilder().setCreatedAt(event0.getCreatedAt() + 1));
        Event event2Older = MoreEvents.finalize(signer, event0.toBuilder().setCreatedAt(event0.getCreatedAt() - 1));

        List<Event> events = List.of(event0, event1Newer, event2Older);
        List<OkResponse> oks = nostrTemplate.send(events)
                .collectList()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();
        assertThat(oks.stream().filter(OkResponse::getSuccess).count(), is((long) events.size()));

        Filter.Builder eventsFilterBuilder = Filter.newBuilder()
                .setIds(IdList.newBuilder().addAllValues(events.stream()
                        .map(Event::getId)
                        .toList()));

        List<Event> fetchedEvents = nostrTemplate.fetchEvents(ReqRequest.newBuilder()
                        .setId(MoreSubscriptionIds.random().getId())
                        .addFilters(eventsFilterBuilder.setLimit(1))
                        .addFilters(eventsFilterBuilder.setLimit(2))
                        .addFilters(eventsFilterBuilder.setLimit(3))
                        .addFilters(eventsFilterBuilder)
                        .build())
                .collectList()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(fetchedEvents, hasSize(events.size()));
        assertThat(fetchedEvents.get(0), is(event1Newer));
        assertThat(fetchedEvents.get(1), is(event0));
        assertThat(fetchedEvents.get(2), is(event2Older));
    }

    @Test
    void itShouldFetchEventsWithoutTagsWithMultiFilterWithTags() {
        Signer signer = SimpleSigner.random();

        Event event0 = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM"));
        Event event1Newer = MoreEvents.finalize(signer, event0.toBuilder().setCreatedAt(event0.getCreatedAt() + 1));
        Event event2Older = MoreEvents.finalize(signer, event0.toBuilder().setCreatedAt(event0.getCreatedAt() - 1));

        List<Event> events = List.of(event0, event1Newer, event2Older);
        List<OkResponse> oks = nostrTemplate.send(events)
                .collectList()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();
        assertThat(oks.stream().filter(OkResponse::getSuccess).count(), is((long) events.size()));

        // one filter matches event, others do not match... should return first event
        Filter matchingFilter = Filter.newBuilder()
                .setIds(IdList.newBuilder().addValues(event0.getId()))
                .build();

        Filter.Builder nonMatchingFilter0 = Filter.newBuilder(matchingFilter)
                .setAuthors(IdList.newBuilder().addValues(ByteString.copyFrom(SimpleSigner.random().getPublicKey().value.toByteArray())));

        Filter.Builder nonMatchingFilter1 = Filter.newBuilder(matchingFilter)
                .setAuthors(IdList.newBuilder().addValues(ByteString.copyFrom(SimpleSigner.random().getPublicKey().value.toByteArray())))
                .addTags(TagFilter.newBuilder()
                        .setName(IndexedTag.e.name())
                        .addValues(EventId.of(event0.getId()).toHex())
                        .build());

        List<Event> fetchedEvents = nostrTemplate.fetchEvents(ReqRequest.newBuilder()
                        .setId(MoreSubscriptionIds.random().getId())
                        .addFilters(nonMatchingFilter0)
                        .addFilters(matchingFilter)
                        .addFilters(nonMatchingFilter1)
                        .build())
                .collectList()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(fetchedEvents, hasSize(1));
        assertThat(fetchedEvents.get(0), is(event0));
    }

    @RepeatedTest(5)
    void itShouldVerifyEphemeralEventBehaviour0() {
        Signer signer = SimpleSigner.random();

        Event ephemeralEvent0 = MoreEvents.finalize(signer, MoreEvents.withEventId(Event.newBuilder()
                .setCreatedAt(Instant.now().getEpochSecond())
                .setPubkey(ByteString.fromHex(signer.getPublicKey().value.toHex()))
                .setKind(20_000)
                .setContent("GM")));

        OkResponse ok0 = nostrTemplate.send(ephemeralEvent0)
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(ok0.getEventId(), is(ephemeralEvent0.getId()));
        assertThat(ok0.getMessage(), is(""));
        assertThat(ok0.getSuccess(), is(true));

        Optional<Event> fetchedEvent0 = nostrTemplate.fetchEventById(EventId.of(ephemeralEvent0))
                .blockOptional(Duration.ofSeconds(5));

        assertThat(fetchedEvent0.isPresent(), is(false));
    }

    @RepeatedTest(5)
    void itShouldVerifyReplaceableEventBehaviour0() {
        Signer signer = SimpleSigner.random();

        ProfileMetadata metadata0 = ProfileMetadata.newBuilder()
                .setName("name")
                .setAbout("about")
                .setPicture(URI.create("https://www.example.com/example.png").toString())
                .build();

        Event event0 = MoreEvents.createFinalizedMetadata(signer, metadata0);
        Event event1Newer = MoreEvents.finalize(signer, event0.toBuilder().setCreatedAt(event0.getCreatedAt() + 1));

        assertThat("sanity check", event1Newer.getCreatedAt(), is(greaterThan(event0.getCreatedAt())));

        List<Event> events = List.of(event0, event1Newer);
        List<OkResponse> oks = nostrTemplate.send(events)
                .collectList()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        // ok0 might contain an error flag - depending on which event arrives first! But ok1 MUST be successful.
        OkResponse ok1 = oks.stream()
                .filter(it -> event1Newer.getId().equals(it.getEventId()))
                .findFirst().orElseThrow();
        assertThat(ok1.getMessage(), is(""));
        assertThat(ok1.getSuccess(), is(true));

        assertThat(oks.stream().anyMatch(OkResponse::getSuccess), is(true));

        List<Event> fetchedEvents = nostrTemplate.fetchEvents(ReqRequest.newBuilder()
                        .setId(MoreSubscriptionIds.random().getId())
                        .addFilters(Filter.newBuilder()
                                .setKinds(KindList.newBuilder().addValues(event0.getKind()))
                                .setAuthors(IdList.newBuilder().addValues(ByteString.copyFrom(signer.getPublicKey().value.toByteArray())))
                                .build())
                        .build())
                .collectList()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(fetchedEvents, hasSize(1));
        assertThat(fetchedEvents.getFirst(), is(event1Newer));
    }

    @RepeatedTest(5)
    void itShouldVerifyReplaceableEventBehaviour1NewerEventsExist() {
        Signer signer = SimpleSigner.random();

        ProfileMetadata metadata = ProfileMetadata.newBuilder()
                .setName("name")
                .setAbout("about")
                .setPicture(URI.create("https://www.example.com/example.png").toString())
                .build();

        Event event0 = MoreEvents.createFinalizedMetadata(signer, metadata);
        Event event1Newer = MoreEvents.finalize(signer, event0.toBuilder().setCreatedAt(event0.getCreatedAt() + 1));
        Event event2Older = MoreEvents.finalize(signer, event0.toBuilder().setCreatedAt(event0.getCreatedAt() - 1));

        OkResponse ok0 = nostrTemplate.send(event0)
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();
        assertThat(ok0.getMessage(), is(""));
        assertThat(ok0.getSuccess(), is(true));

        OkResponse ok1 = nostrTemplate.send(event1Newer)
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();
        assertThat(ok1.getMessage(), is(""));
        assertThat(ok1.getSuccess(), is(true));

        OkResponse ok2 = nostrTemplate.send(event2Older)
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();
        assertThat(ok2.getMessage(), is("duplicate: A newer version of this event already exists."));
        assertThat(ok2.getSuccess(), is(true));

        List<Event> fetchedEvents = nostrTemplate.fetchEvents(ReqRequest.newBuilder()
                        .setId(MoreSubscriptionIds.random().getId())
                        .addFilters(Filter.newBuilder()
                                .setKinds(KindList.newBuilder().addValues(event0.getKind()))
                                .setAuthors(IdList.newBuilder().addValues(ByteString.copyFrom(signer.getPublicKey().value.toByteArray())))
                                .build())
                        .build())
                .collectList()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(fetchedEvents, hasSize(1));
        assertThat(fetchedEvents.getFirst(), is(event1Newer));
    }

    @RepeatedTest(5)
    void itShouldVerifyReplaceableEventBehaviour2LowerIdWithSameCreatedAtTimestampCanBeInserted() {
        Signer signer = SimpleSigner.random();

        ProfileMetadata metadata = ProfileMetadata.newBuilder()
                .setName("name")
                .setAbout("about")
                .setPicture(URI.create("https://www.example.com/example.png").toString())
                .build();

        Event event1WithLowerId = MoreEvents.finalize(signer, Nip13.mineEvent(Nip1.createMetadata(signer.getPublicKey(), metadata), 16));
        Event event0 = MoreEvents.finalize(signer, Nip1.createMetadata(signer.getPublicKey(), metadata)
                .setCreatedAt(event1WithLowerId.getCreatedAt()));

        assertThat("sanity check", event1WithLowerId.getCreatedAt(), is(event0.getCreatedAt()));
        // this check might fail - unlikely, but can happen!
        assertThat("sanity check", EventId.of(event1WithLowerId), is(lessThan(EventId.of(event0))));

        OkResponse ok0 = nostrTemplate.send(event0)
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();
        assertThat(ok0.getMessage(), is(""));
        assertThat(ok0.getSuccess(), is(true));

        OkResponse ok1 = nostrTemplate.send(event1WithLowerId)
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();
        assertThat(ok1.getMessage(), is(""));
        assertThat(ok1.getSuccess(), is(true));

        List<Event> fetchedEvents = nostrTemplate.fetchEvents(ReqRequest.newBuilder()
                        .setId(MoreSubscriptionIds.random().getId())
                        .addFilters(Filter.newBuilder()
                                .setKinds(KindList.newBuilder().addValues(event0.getKind()))
                                .setAuthors(IdList.newBuilder().addValues(ByteString.copyFrom(signer.getPublicKey().value.toByteArray())))
                                .build())
                        .build())
                .collectList()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(fetchedEvents, hasSize(1));
        assertThat(fetchedEvents.getFirst(), is(event1WithLowerId));
    }

    @RepeatedTest(5)
    void itShouldVerifyReplaceableEventBehaviour3GreaterIdWithSameCreatedAtTimestampCanNotBeInserted() {
        Signer signer = SimpleSigner.random();

        ProfileMetadata metadata = ProfileMetadata.newBuilder()
                .setName("name")
                .setAbout("about")
                .setPicture(URI.create("https://www.example.com/example.png").toString())
                .build();

        Event event0WithLowerId = MoreEvents.finalize(signer, Nip13.mineEvent(Nip1.createMetadata(signer.getPublicKey(), metadata), 16));
        Event event1 = MoreEvents.finalize(signer, Nip1.createMetadata(signer.getPublicKey(), metadata)
                .setCreatedAt(event0WithLowerId.getCreatedAt()));

        assertThat("sanity check", event0WithLowerId.getCreatedAt(), is(event1.getCreatedAt()));
        // this check might fail - unlikely, but can happen!
        assertThat("sanity check", EventId.of(event0WithLowerId), is(lessThan(EventId.of(event1))));

        OkResponse ok0 = nostrTemplate.send(event0WithLowerId)
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();
        assertThat(ok0.getMessage(), is(""));
        assertThat(ok0.getSuccess(), is(true));

        OkResponse ok2 = nostrTemplate.send(event1)
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();
        assertThat(ok2.getMessage(), is("duplicate: A version of this event with the same timestamp and a lower id already exists."));
        assertThat(ok2.getSuccess(), is(true));

        List<Event> fetchedEvents = nostrTemplate.fetchEvents(ReqRequest.newBuilder()
                        .setId(MoreSubscriptionIds.random().getId())
                        .addFilters(Filter.newBuilder()
                                .setKinds(KindList.newBuilder().addValues(event1.getKind()))
                                .setAuthors(IdList.newBuilder().addValues(ByteString.copyFrom(signer.getPublicKey().value.toByteArray())))
                                .build())
                        .build())
                .collectList()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(fetchedEvents, hasSize(1));
        assertThat(fetchedEvents.getFirst(), is(event0WithLowerId));
    }

    @RepeatedTest(5)
    void itShouldVerifyAddressableEventBehaviour0() {
        Signer signer = SimpleSigner.random();

        Event event0 = MoreEvents.finalize(signer, Nip1.createAddressableEvent(signer.getPublicKey(), "GM", "d"));
        Event event1Newer = MoreEvents.finalize(signer, event0.toBuilder().setCreatedAt(event0.getCreatedAt() + 1));

        assertThat("sanity check", event1Newer.getCreatedAt(), is(greaterThan(event0.getCreatedAt())));

        List<Event> events = List.of(event0, event1Newer);
        List<OkResponse> oks = nostrTemplate.send(events)
                .collectList()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        // ok0 might contain an error flag - depending on which event arrives first! But ok1 MUST be successful.
        OkResponse ok1 = oks.stream()
                .filter(it -> event1Newer.getId().equals(it.getEventId()))
                .findFirst().orElseThrow();
        assertThat(ok1.getMessage(), is(""));
        assertThat(ok1.getSuccess(), is(true));

        assertThat(oks.stream().anyMatch(OkResponse::getSuccess), is(true));

        List<Event> fetchedEvents = nostrTemplate.fetchEvents(ReqRequest.newBuilder()
                        .setId(MoreSubscriptionIds.random().getId())
                        .addFilters(Filter.newBuilder()
                                .setKinds(KindList.newBuilder().addValues(event0.getKind()))
                                .setAuthors(IdList.newBuilder().addValues(ByteString.copyFrom(signer.getPublicKey().value.toByteArray())))
                                .build())
                        .build())
                .collectList()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(fetchedEvents, hasSize(1));
        assertThat(fetchedEvents.getFirst(), is(event1Newer));
    }

    @RepeatedTest(5)
    void itShouldVerifyAddressableEventBehaviour1NewerEventsDoNotExist() {
        Signer signer = SimpleSigner.random();

        Event event0 = MoreEvents.finalize(signer, Nip1.createAddressableEvent(signer.getPublicKey(), "GM", "test"));
        Event event1Older = MoreEvents.finalize(signer, event0.toBuilder().setCreatedAt(event0.getCreatedAt() - 1));
        Event event2DifferentTag = MoreEvents.finalize(signer, Nip1.createAddressableEvent(signer.getPublicKey(), "GM",
                        MoreTags.findByNameSingle(event0, IndexedTag.d.name())
                                .map(it -> it.getValues(0))
                                .orElseThrow()
                                .repeat(2)
                )
                .setCreatedAt(event0.getCreatedAt()));

        assertThat("sanity check", event1Older.getTagsList(), is(event0.getTagsList()));
        assertThat("sanity check", event1Older.getCreatedAt(), is(lessThan(event0.getCreatedAt())));
        assertThat("sanity check", event2DifferentTag.getTagsList(), is(not(event0.getTagsList())));
        assertThat("sanity check", event2DifferentTag.getCreatedAt(), is(event0.getCreatedAt()));

        OkResponse ok0 = nostrTemplate.send(event0)
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();
        assertThat(ok0.getMessage(), is(""));
        assertThat(ok0.getSuccess(), is(true));

        OkResponse ok2 = nostrTemplate.send(event1Older)
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();
        assertThat(ok2.getMessage(), is("duplicate: A newer version of this event already exists."));
        assertThat(ok2.getSuccess(), is(true));

        OkResponse ok3 = nostrTemplate.send(event2DifferentTag)
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();
        assertThat(ok3.getMessage(), is(""));
        assertThat(ok3.getSuccess(), is(true));

        List<Event> fetchedEvents = nostrTemplate.fetchEvents(ReqRequest.newBuilder()
                        .setId(MoreSubscriptionIds.random().getId())
                        .addFilters(Filter.newBuilder()
                                .setKinds(KindList.newBuilder().addValues(event0.getKind()))
                                .setAuthors(IdList.newBuilder().addValues(ByteString.copyFrom(signer.getPublicKey().value.toByteArray())))
                                .build())
                        .build())
                .collectList()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(fetchedEvents, hasSize(2));
        assertThat(fetchedEvents, hasItem(event0));
        assertThat(fetchedEvents, hasItem(event2DifferentTag));
        assertThat(fetchedEvents, not(hasItem(event1Older)));
    }

    @RepeatedTest(5)
    void itShouldVerifyAddressableEventBehaviour2NewerEventsExist() {
        Signer signer = SimpleSigner.random();

        Event event0 = MoreEvents.finalize(signer, Nip1.createAddressableEvent(signer.getPublicKey(), "GM", "d"));
        Event event1Newer = MoreEvents.finalize(signer, event0.toBuilder().setCreatedAt(event0.getCreatedAt() + 1));
        Event event2Older = MoreEvents.finalize(signer, event0.toBuilder().setCreatedAt(event0.getCreatedAt() - 1));

        OkResponse ok0 = nostrTemplate.send(event0)
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();
        assertThat(ok0.getMessage(), is(""));
        assertThat(ok0.getSuccess(), is(true));

        OkResponse ok1 = nostrTemplate.send(event1Newer)
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();
        assertThat(ok1.getMessage(), is(""));
        assertThat(ok1.getSuccess(), is(true));

        OkResponse ok2 = nostrTemplate.send(event2Older)
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();
        assertThat(ok2.getMessage(), is("duplicate: A newer version of this event already exists."));
        assertThat(ok2.getSuccess(), is(true));

        List<Event> fetchedEvents = nostrTemplate.fetchEvents(ReqRequest.newBuilder()
                        .setId(MoreSubscriptionIds.random().getId())
                        .addFilters(Filter.newBuilder()
                                .setKinds(KindList.newBuilder().addValues(event0.getKind()))
                                .setAuthors(IdList.newBuilder().addValues(ByteString.copyFrom(signer.getPublicKey().value.toByteArray())))
                                .build())
                        .build())
                .collectList()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(fetchedEvents, hasSize(1));
        assertThat(fetchedEvents.getFirst(), is(event1Newer));
    }

    @Test
    void itShouldVerifyAddressableEventBehaviour3MissingDTag() {
        Signer signer = SimpleSigner.random();

        Event invalidEvent0 = MoreEvents.finalize(signer, Nip1.createAddressableEvent(signer.getPublicKey(), "GM", "<will me removed>")
                .clearTags());

        OkResponse ok0 = nostrTemplate.send(invalidEvent0)
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(ok0.getMessage(), is("invalid: Missing 'd' tag."));
        assertThat(ok0.getSuccess(), is(false));
    }

    @Test
    void itShouldVerifyAddressableEventBehaviour3MissingFirstValueOfDTag() {
        Signer signer = SimpleSigner.random();

        Event event0WithEmptyDTag = MoreEvents.finalize(signer, Nip1.createAddressableEvent(signer.getPublicKey(), "GM", null));

        OkResponse ok0 = nostrTemplate.send(event0WithEmptyDTag)
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(ok0.getMessage(), is(""));
        assertThat(ok0.getSuccess(), is(true));
    }

    @Test
    void itShouldVerifyAddressableEventBehaviour4NullFirstValueOfDTag() {
        Response response = nostrTemplate.publishPlainMono("""
                        [
                          "EVENT",
                          {
                            "id": "0cd5d30f035482835ffaeb8bb6ac0b77f0d3cafd310f2067323027715ed61f6f",
                            "pubkey":"34bed500d9662b4203ceb59609badab4af9b0b8043625372cc797e099db8b1be",
                            "created_at":1714086553,
                            "kind":30000,
                            "tags":[["d", null, "test"]],
                            "content":"GM",
                            "sig":"54e3047e7c4d9c7567808edfc55f23ae0f0bca908fa29da22b9e307e67a1762918a48a9a3d83c8915be54701b1d343b3ddb99cde8860c199330bd9a5c0ff2fb4"
                          }
                        ]
                        """)
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        // NIP-01: "OK messages MUST be sent in response to EVENT messages" - also to unreadable ones (if possible)
        assertThat(response.getKindCase(), is(Response.KindCase.OK));
        assertThat(response.getOk().getEventId(), is(ByteString.fromHex("0cd5d30f035482835ffaeb8bb6ac0b77f0d3cafd310f2067323027715ed61f6f")));
        assertThat(response.getOk().getSuccess(), is(false));
        assertThat(response.getOk().getMessage(), is("invalid: Expected 'tags[0][1]' to be a string"));
    }

    @Test
    void itShouldVerifyAddressableEventBehaviour5MultipleDTags() {
        Signer signer = SimpleSigner.random();

        Event.Builder prototype = Nip1.createAddressableEvent(signer.getPublicKey(), "GM", null).clearTags();
        Event event0WithEmptyDTag = MoreEvents.finalize(signer, prototype
                .addTags(MoreTags.d("0"))
                .addTags(MoreTags.d()));

        OkResponse ok0 = nostrTemplate.send(event0WithEmptyDTag)
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(ok0.getMessage(), is("invalid: Multiple 'd' tags are not allowed."));
        assertThat(ok0.getSuccess(), is(false));
    }

    @Test
    void itShouldVerifyCountIsNotSupportedByDefault() {
        Signer signer0 = SimpleSigner.random();
        Signer signer1 = SimpleSigner.random();

        Optional<CountResult> countBefore = nostrTemplate.countEvents(CountRequest.newBuilder()
                        .setId(MoreSubscriptionIds.random().getId())
                        .addFilters(Filter.newBuilder()
                                .setAuthors(IdList.newBuilder().addValues(ByteString.fromHex(signer0.getPublicKey().value.toHex())).addValues(ByteString.fromHex(signer1.getPublicKey().value.toHex())))
                                .build())
                        .build())
                .next()
                .blockOptional(Duration.ofSeconds(5));

        assertThat("COUNT is not supported", countBefore.isEmpty());
    }

    @Test
    void itShouldDeclineInvalidMessage0() {
        Response response = nostrTemplate.publishPlainMono("")
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(response.getKindCase(), is(Response.KindCase.NOTICE));
        assertThat(response.getNotice().getMessage(), is("Error while parsing message: Invalid JSON"));
    }

    @Test
    void itShouldDeclineInvalidMessage1() {
        Response response = nostrTemplate.publishPlainMono("null")
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(response.getKindCase(), is(Response.KindCase.NOTICE));
        assertThat(response.getNotice().getMessage(), is("Error while parsing message: Expected message to be a JSON array"));
    }

    @Test
    void itShouldDeclineInvalidMessage2() {
        Response response = nostrTemplate.publishPlainMono("[]")
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(response.getKindCase(), is(Response.KindCase.NOTICE));
        assertThat(response.getNotice().getMessage(), is("Error while parsing message: Missing message type"));
    }

    @Test
    void itShouldDeclineInvalidMessage3() {
        Response response = nostrTemplate.publishPlainMono("GM")
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(response.getKindCase(), is(Response.KindCase.NOTICE));
        assertThat(response.getNotice().getMessage(), is("Error while parsing message: Invalid JSON"));
    }

    @Test
    void itShouldDeclineInvalidMessage4EmptyEvent() {
        Response response = nostrTemplate.publishPlainMono("""
                        [
                          "EVENT",
                          {}
                        ]
                        """)
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(response.getKindCase(), is(Response.KindCase.NOTICE));
        assertThat(response.getNotice().getMessage(), is("Error while parsing message: Missing property 'id'"));
    }

    @Test
    void itShouldDeclineInvalidMessage5UnknownType() {
        Response response = nostrTemplate.publishPlainMono("""
                        [
                          "NOTICE",
                          "GM"
                        ]
                        """)
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(response.getKindCase(), is(Response.KindCase.NOTICE));
        assertThat(response.getNotice().getMessage(), is("error: Cannot handle message of unknown type."));
    }

    @Test
    void itShouldDeclineInvalidMessage6UnknownTypeKindNotSet() {
        Response response = nostrTemplate.publishPlainMono("""
                        [
                          "KIND_NOT_SET",
                          {}
                        ]
                        """)
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(response.getKindCase(), is(Response.KindCase.NOTICE));
        assertThat(response.getNotice().getMessage(), is("error: Cannot handle message of unknown type."));
    }

    // NIP-01: OK needs the event id - without a readable id, a NOTICE is the only possible answer
    @Test
    void itShouldNotifyOnEventWithUnreadableId() {
        Event event = MoreEvents.createFinalizedTextNote(SimpleSigner.random(), "GM");
        String eventJson = JsonWriter.toJson(event);
        String id = EventId.of(event).toHex();

        for (String invalidId : List.of("\"xyz\"", "1", "null")) {
            Response response = nostrTemplate.publishPlainMono("[\"EVENT\",%s]".formatted(
                            eventJson.replace("\"%s\"".formatted(id), invalidId)))
                    .blockOptional(Duration.ofSeconds(5))
                    .orElseThrow();

            assertThat(invalidId, response.getKindCase(), is(Response.KindCase.NOTICE));
            assertThat(invalidId, response.getNotice().getMessage(), startsWith("Error while parsing message: "));
        }
    }

    // NIP-01: ids are 64-character lowercase hex strings - others are not sent back
    @Test
    void itShouldNotifyOnEventWithNonCanonicalId() {
        Event event = MoreEvents.createFinalizedTextNote(SimpleSigner.random(), "GM");
        String eventJson = JsonWriter.toJson(event);
        String id = EventId.of(event).toHex();

        for (String invalidId : List.of(id.toUpperCase(), id.substring(2), id + "ab", id.repeat(4_000))) {
            Response response = nostrTemplate.publishPlainMono("[\"EVENT\",%s]".formatted(eventJson.replace(id, invalidId)))
                    .blockOptional(Duration.ofSeconds(5))
                    .orElseThrow();

            assertThat(response.getKindCase(), is(Response.KindCase.NOTICE));
            assertThat(response.getNotice().getMessage(), is("invalid: Event id must be a 64-character lowercase hex string."));
        }
    }

    /**
     * NIP-01 defines no response to "CLOSE" messages ("CLOSED" is sent when the relay refuses or ends a subscription).
     * Closing unknown subscriptions is silently ignored.
     */
    @Test
    void itShouldNotRespondToCloseMessagesForUnknownSubscriptions() {
        SubscriptionId subscriptionId = MoreSubscriptionIds.random();
        try (RawNostrClient client = RawNostrClient.connect(relayUri)) {
            client.send("[\"CLOSE\",\"%s\"]".formatted(subscriptionId.getId()));
            client.send("[\"REQ\",\"%s\",{\"limit\":0}]".formatted(subscriptionId.getId()));

            Response response = client.next();
            assertThat(response.getKindCase(), is(Response.KindCase.EOSE));
            assertThat(response.getEose().getSubscriptionId(), is(subscriptionId.getId()));
        }
    }

    @Test
    void itShouldVerifyErrorResponseIfAuthIsNotSupported() {
        Signer signer = SimpleSigner.random();

        Event authEvent = MoreEvents.finalize(signer, Nip42.createAuthEvent(signer.getPublicKey(),
                "challengestringhere",
                nostrTemplate.getRelayUri()));

        OkResponse response = nostrTemplate.auth(authEvent)
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(response.getEventId(), is(authEvent.getId()));
        assertThat(response.getMessage(), is("error: AUTH is not supported."));
        assertThat(response.getSuccess(), is(false));
    }

    // NIP-01 defines single-letter tag filters only: ignoring others would match more events than requested
    @Test
    void itShouldRefuseTagFiltersOtherThanSingleLetters() {
        for (String type : List.of("REQ", "COUNT")) {
            String subscriptionId = MoreSubscriptionIds.random().getId();
            Response response = nostrTemplate.publishPlainMono("[\"%s\",\"%s\",{\"#alt\":[\"x\"]}]".formatted(type, subscriptionId))
                    .blockOptional(Duration.ofSeconds(5))
                    .orElseThrow();

            assertThat(type, response.getKindCase(), is(Response.KindCase.CLOSED));
            assertThat(type, response.getClosed().getSubscriptionId(), is(subscriptionId));
            assertThat(type, response.getClosed().getMessage(), is("unsupported: Tag filters must be a single letter (a-z, A-Z)."));
        }
    }

    @Test
    void itShouldTreatNullTagFiltersLikeAbsentOnes() {
        String hashtag = MoreSubscriptionIds.random().getId();
        Signer signer = SimpleSigner.random();
        Event event = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM").addTags(MoreTags.named("t", hashtag)));
        assertThat(nostrTemplate.send(event).blockOptional(Duration.ofSeconds(5)).orElseThrow().getSuccess(), is(true));

        List<Response> responses = nostrTemplate.publishPlain("[\"REQ\",\"%s\",{\"#t\":[\"%s\"],\"#e\":null,\"#alt\":null}]"
                        .formatted(MoreSubscriptionIds.random().getId(), hashtag))
                .takeUntil(it -> it.getKindCase() != Response.KindCase.EVENT)
                .collectList()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(responses, hasSize(2));
        assertThat(responses.getFirst().getEvent().getEvent(), is(event));
        assertThat(responses.getLast().getKindCase(), is(Response.KindCase.EOSE));
    }

    // NIP-01: "CLOSED messages MUST be sent in response to a REQ when the relay refuses to fulfill it"
    @Test
    void itShouldRefuseRequestsWithDuplicateKeysWithClosed() {
        String subscriptionId = MoreSubscriptionIds.random().getId();
        Response response = nostrTemplate.publishPlain("[\"REQ\",\"%s\",{\"kinds\":[1],\"kinds\":[2]}]".formatted(subscriptionId))
                .next()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(response.getKindCase(), is(Response.KindCase.CLOSED));
        assertThat(response.getClosed().getSubscriptionId(), is(subscriptionId));
        assertThat(response.getClosed().getMessage(), startsWith("invalid: "));
    }

    @Test
    void itShouldVerifyErrorResponseIfCountIsNotSupported() {
        Signer signer = SimpleSigner.random();

        String subscriptionId = MoreSubscriptionIds.random().getId();
        Response response = nostrTemplate.publish(Request.newBuilder()
                        .setCount(CountRequest.newBuilder()
                                .setId(subscriptionId)
                                .addFilters(Filter.newBuilder()
                                        .setAuthors(IdList.newBuilder().addValues(ByteString.fromHex(signer.getPublicKey().value.toHex())))
                                        .build())
                                .build())
                        .build())
                .next()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(response.getKindCase(), is(Response.KindCase.CLOSED));

        ClosedResponse closed = response.getClosed();

        assertThat(closed.getSubscriptionId(), is(subscriptionId));
        assertThat(closed.getMessage(), is("error: COUNT is not supported."));
    }
}
