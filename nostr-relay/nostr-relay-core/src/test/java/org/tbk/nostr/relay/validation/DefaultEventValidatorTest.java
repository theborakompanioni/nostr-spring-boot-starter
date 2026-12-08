package org.tbk.nostr.relay.validation;

import com.google.protobuf.ByteString;
import org.junit.jupiter.api.Test;
import org.springframework.validation.BindException;
import org.springframework.validation.Errors;
import org.springframework.validation.FieldError;
import org.springframework.validation.ValidationUtils;
import org.tbk.nostr.base.EventId;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.nips.Nip1;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.TagValue;
import org.tbk.nostr.util.MoreEvents;
import org.tbk.nostr.util.MoreTags;

import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

class DefaultEventValidatorTest {

    private static final SimpleSigner SIGNER = SimpleSigner.random();

    private final DefaultEventValidator sut = new DefaultEventValidator();

    private Errors validate(Event event) {
        BindException errors = new BindException(event, "event");
        ValidationUtils.invokeValidator(sut, event, errors);
        return errors;
    }

    private static List<String> fieldsWithErrors(Errors errors) {
        return errors.getFieldErrors().stream().map(FieldError::getField).toList();
    }

    private static List<String> errorCodes(Errors errors) {
        return errors.getFieldErrors().stream().map(FieldError::getCode).toList();
    }

    private static Event signed(Event.Builder builder) {
        return MoreEvents.finalize(SIGNER, builder);
    }

    private static Event signedWithTags(TagValue... tags) {
        return signed(Nip1.createTextNote(SIGNER.getPublicKey(), "GM").addAllTags(List.of(tags)));
    }

    @Test
    void itShouldAcceptValidSignedEvent() {
        Event event = MoreEvents.createFinalizedTextNote(SIGNER, "GM");

        assertThat(validate(event).hasErrors(), is(false));
    }

    @Test
    void itShouldAcceptValidSignedEventWithEmptyContent() {
        Event event = MoreEvents.createFinalizedTextNote(SIGNER, "");

        assertThat(validate(event).hasErrors(), is(false));
    }

    @Test
    void itShouldRejectTamperedContent() {
        Event event = MoreEvents.createFinalizedTextNote(SIGNER, "GM").toBuilder()
                .setContent("GN")
                .build();

        Errors errors = validate(event);
        assertThat(fieldsWithErrors(errors), is(List.of("sig")));
        assertThat(errors.getFieldError("sig").getDefaultMessage(), is("Invalid id."));
    }

    @Test
    void itShouldRejectTamperedId() {
        Event event = MoreEvents.createFinalizedTextNote(SIGNER, "GM").toBuilder()
                .setId(ByteString.copyFrom(EventId.random().toByteArray()))
                .build();

        Errors errors = validate(event);
        assertThat(fieldsWithErrors(errors), is(List.of("sig")));
        assertThat(errors.getFieldError("sig").getDefaultMessage(), is("Invalid id."));
    }

    @Test
    void itShouldRejectTamperedSignature() {
        Event original = MoreEvents.createFinalizedTextNote(SIGNER, "GM");
        byte[] sig = original.getSig().toByteArray();
        sig[0] ^= 0x01;
        Event event = original.toBuilder().setSig(ByteString.copyFrom(sig)).build();

        Errors errors = validate(event);
        assertThat(fieldsWithErrors(errors), is(List.of("sig")));
        assertThat(errors.getFieldError("sig").getDefaultMessage(), is("Invalid signature."));
    }

    @Test
    void itShouldRejectSignatureOfOtherEvent() {
        Event other = MoreEvents.createFinalizedTextNote(SIGNER, "other");
        Event event = MoreEvents.createFinalizedTextNote(SIGNER, "GM").toBuilder()
                .setSig(other.getSig())
                .build();

        Errors errors = validate(event);
        assertThat(errors.getFieldError("sig").getDefaultMessage(), is("Invalid signature."));
    }

    @Test
    void itShouldRejectEventSignedByOtherKey() {
        SimpleSigner otherSigner = SimpleSigner.random();
        Event other = MoreEvents.finalize(otherSigner, Nip1.createTextNote(otherSigner.getPublicKey(), "GM"));
        // claim the event was created by SIGNER, keeping the signature of otherSigner
        Event.Builder tampered = other.toBuilder()
                .setPubkey(ByteString.fromHex(SIGNER.getPublicKey().value.toHex()));
        Event event = MoreEvents.withEventId(tampered).build();

        Errors errors = validate(event);
        assertThat(errors.getFieldError("sig").getDefaultMessage(), is("Invalid signature."));
    }

    @Test
    void itShouldRejectZeroSignature() {
        Event event = MoreEvents.createFinalizedTextNote(SIGNER, "GM").toBuilder()
                .setSig(ByteString.copyFrom(new byte[64]))
                .build();

        Errors errors = validate(event);
        assertThat(fieldsWithErrors(errors), is(List.of("sig")));
        assertThat(errors.getFieldError("sig").getDefaultMessage(), is("Invalid signature."));
    }

    /**
     * Signatures of invalid length must be rejected (instead of failing with an exception, which would abort
     * handling the request without an OK response).
     */
    @Test
    void itShouldRejectSignatureOfInvalidLength() {
        Event valid = MoreEvents.createFinalizedTextNote(SIGNER, "GM");
        for (int length : new int[]{0, 2, 63, 65}) {
            Event event = valid.toBuilder()
                    .setSig(ByteString.copyFrom(new byte[length]))
                    .build();

            Errors errors = validate(event);
            assertThat(fieldsWithErrors(errors), is(List.of("sig")));
            assertThat(errors.getFieldError("sig").getDefaultMessage(), is("Invalid signature."));
        }
    }

    @Test
    void itShouldRejectInvalidIdLength() {
        Event event = MoreEvents.createFinalizedTextNote(SIGNER, "GM").toBuilder()
                .setId(ByteString.copyFrom(new byte[31]))
                .build();

        Errors errors = validate(event);
        assertThat(fieldsWithErrors(errors), hasItems("id", "sig"));
        assertThat(errorCodes(errors), hasItem("event.id.invalid"));
    }

    @Test
    void itShouldRejectInvalidKind() {
        Event below = signed(Nip1.createTextNote(SIGNER.getPublicKey(), "GM").setKind(-1));
        Event above = signed(Nip1.createTextNote(SIGNER.getPublicKey(), "GM").setKind(65_536));

        assertThat(fieldsWithErrors(validate(below)), is(List.of("kind")));
        assertThat(fieldsWithErrors(validate(above)), is(List.of("kind")));
    }

    @Test
    void itShouldAcceptKindBoundaries() {
        Event min = signed(Nip1.createTextNote(SIGNER.getPublicKey(), "GM").setKind(0));
        Event max = signed(Nip1.createTextNote(SIGNER.getPublicKey(), "GM").setKind(65_535));

        assertThat(validate(min).hasErrors(), is(false));
        assertThat(validate(max).hasErrors(), is(false));
    }

    @Test
    void itShouldRejectNegativeCreatedAt() {
        Event event = signed(Nip1.createTextNote(SIGNER.getPublicKey(), "GM").setCreatedAt(-1L));

        Errors errors = validate(event);
        assertThat(fieldsWithErrors(errors), is(List.of("createdAt")));
        assertThat(errorCodes(errors), is(List.of("event.created_at.invalid")));
    }

    @Test
    void itShouldRejectZeroCreatedAt() {
        // `finalize` would replace a zero timestamp with the current time
        Event.Builder builder = Nip1.createTextNote(SIGNER.getPublicKey(), "GM").setCreatedAt(0L);
        Event event = SIGNER.sign(MoreEvents.withEventId(builder)).build();

        Errors errors = validate(event);
        assertThat(fieldsWithErrors(errors), is(List.of("createdAt")));
        assertThat(errorCodes(errors), is(List.of("event.created_at.invalid")));
    }

    @Test
    void itShouldRejectInvalidPubkeyLength() {
        Event event = MoreEvents.createFinalizedTextNote(SIGNER, "GM").toBuilder()
                .setPubkey(ByteString.copyFrom(new byte[31]))
                .build();

        Errors errors = validate(event);
        assertThat(fieldsWithErrors(errors), hasItems("pubkey", "sig"));
        assertThat(errorCodes(errors), hasItem("event.pubkey.invalid"));
    }

    @Test
    void itShouldAcceptValidTags() {
        Event referenced = MoreEvents.createFinalizedTextNote(SIGNER, "referenced");
        Event event = signedWithTags(
                MoreTags.e(referenced),
                MoreTags.e(EventId.of(referenced).toHex(), ""),
                MoreTags.e(EventId.of(referenced).toHex(), "wss://relay.example.com"),
                MoreTags.p(SIGNER.getPublicKey()),
                MoreTags.a(30_000, SIGNER.getPublicKey(), "identifier"),
                MoreTags.a(10_000, SIGNER.getPublicKey()),
                MoreTags.k(1),
                MoreTags.named("t", "nostr")
        );

        assertThat(validate(event).hasErrors(), is(false));
    }

    @Test
    void itShouldRejectEmptyTagName() {
        Event event = signedWithTags(MoreTags.named("", "value"));

        Errors errors = validate(event);
        assertThat(fieldsWithErrors(errors), is(List.of("tagsList[0].name")));
        assertThat(errorCodes(errors), is(List.of("event.tag.name.invalid")));
    }

    @Test
    void itShouldAcceptTagNameOfMaximumLength() {
        Event event = signedWithTags(MoreTags.named("x".repeat(256), "value"));

        assertThat(validate(event).hasErrors(), is(false));
    }

    @Test
    void itShouldRejectTooLongTagName() {
        Event event = signedWithTags(MoreTags.named("x".repeat(257), "value"));

        Errors errors = validate(event);
        assertThat(fieldsWithErrors(errors), is(List.of("tagsList[0].name")));
    }

    @Test
    void itShouldReportTagErrorsWithIndex() {
        Event event = signedWithTags(MoreTags.k(1), MoreTags.named("e"));

        Errors errors = validate(event);
        assertThat(fieldsWithErrors(errors), is(List.of("tagsList[1].valuesList")));
        assertThat(errorCodes(errors), is(List.of("event.e.tag.value.invalid")));
    }

    @Test
    void itShouldRejectInvalidETags() {
        assertThat(errorCodes(validate(signedWithTags(MoreTags.named("e")))), is(List.of("event.e.tag.value.invalid")));
        assertThat(errorCodes(validate(signedWithTags(MoreTags.named("e", "invalid")))), is(List.of("event.e.tag.value.invalid")));
        assertThat(errorCodes(validate(signedWithTags(MoreTags.named("e", EventId.random().toHex(), "invalid relay")))), is(List.of("event.e.tag.value.invalid")));
    }

    @Test
    void itShouldRejectInvalidPTags() {
        String pubkeyHex = SIGNER.getPublicKey().value.toHex();
        assertThat(errorCodes(validate(signedWithTags(MoreTags.named("p")))), is(List.of("event.p.tag.value.invalid")));
        assertThat(errorCodes(validate(signedWithTags(MoreTags.named("p", "invalid")))), is(List.of("event.p.tag.value.invalid")));
        assertThat(errorCodes(validate(signedWithTags(MoreTags.named("p", pubkeyHex, "invalid relay")))), is(List.of("event.p.tag.value.invalid")));
        assertThat(validate(signedWithTags(MoreTags.named("p", pubkeyHex, ""))).hasErrors(), is(false));
    }

    @Test
    void itShouldRejectInvalidATags() {
        String pubkeyHex = SIGNER.getPublicKey().value.toHex();
        assertThat(errorCodes(validate(signedWithTags(MoreTags.named("a")))), is(List.of("event.a.tag.value.invalid")));
        assertThat(errorCodes(validate(signedWithTags(MoreTags.named("a", "invalid")))), is(List.of("event.a.tag.value.invalid")));
        assertThat(errorCodes(validate(signedWithTags(MoreTags.named("a", "30000:" + pubkeyHex + ":id", "invalid relay")))), is(List.of("event.a.tag.value.invalid")));
    }

    @Test
    void itShouldAcceptArbitraryKTags() {
        // e.g. NIP-22 uses NIP-73 kinds like "web" in "k" tags
        assertThat(validate(signedWithTags(MoreTags.named("k"))).hasErrors(), is(false));
        assertThat(validate(signedWithTags(MoreTags.named("k", "web"))).hasErrors(), is(false));
        assertThat(validate(signedWithTags(MoreTags.named("k", "65535"))).hasErrors(), is(false));
    }
}
