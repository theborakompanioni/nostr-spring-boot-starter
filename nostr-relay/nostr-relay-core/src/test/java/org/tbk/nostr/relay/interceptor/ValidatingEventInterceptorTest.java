package org.tbk.nostr.relay.interceptor;

import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.validation.Errors;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.proto.*;
import org.tbk.nostr.relay.NostrRequestContext;
import org.tbk.nostr.relay.validation.EventValidator;
import org.tbk.nostr.util.MoreEvents;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ValidatingEventInterceptorTest {

    private static final Event EVENT = MoreEvents.createFinalizedTextNote(SimpleSigner.random(), "GM");

    private final List<Response> responses = new ArrayList<>();

    private final StaticMessageSource messageSource = new StaticMessageSource();

    private NostrRequestContext context() {
        NostrRequestContext context = mock(NostrRequestContext.class);
        when(context.add(any())).thenAnswer(invocation -> responses.add(invocation.getArgument(0)));
        return context;
    }

    private static Request eventRequest(Event event) {
        return Request.newBuilder()
                .setEvent(EventRequest.newBuilder().setEvent(event).build())
                .build();
    }

    private static EventValidator rejecting(String code, String defaultMessage) {
        return (event, errors) -> errors.rejectValue("content", code, defaultMessage);
    }

    private static EventValidator counting(AtomicInteger counter) {
        return (event, errors) -> counter.incrementAndGet();
    }

    @Test
    void itShouldPassWithoutValidators() {
        ValidatingEventInterceptor sut = new ValidatingEventInterceptor(List.of(), messageSource);

        assertThat(sut.preHandle(context(), eventRequest(EVENT)), is(true));
        assertThat(responses, is(empty()));
    }

    @Test
    void itShouldPassIfAllValidatorsPass() {
        AtomicInteger counter = new AtomicInteger();
        ValidatingEventInterceptor sut = new ValidatingEventInterceptor(List.of(counting(counter), counting(counter)), messageSource);

        assertThat(sut.preHandle(context(), eventRequest(EVENT)), is(true));
        assertThat(counter.get(), is(2));
        assertThat(responses, is(empty()));
    }

    @Test
    void itShouldRejectWithOkResponseAndDefaultInvalidPrefix() {
        ValidatingEventInterceptor sut = new ValidatingEventInterceptor(List.of(rejecting("test.code", "Test error.")), messageSource);

        assertThat(sut.preHandle(context(), eventRequest(EVENT)), is(false));

        assertThat(responses, hasSize(1));
        assertThat(responses.getFirst().getKindCase(), is(Response.KindCase.OK));
        OkResponse ok = responses.getFirst().getOk();
        assertThat(ok.getEventId(), is(EVENT.getId()));
        assertThat(ok.getSuccess(), is(false));
        assertThat(ok.getMessage(), is("invalid: Test error."));
    }

    @Test
    void itShouldKeepExistingMachineReadablePrefix() {
        for (String prefix : List.of("error:", "invalid:", "duplicate:", "rate-limited:", "pow:", "blocked:")) {
            responses.clear();
            String message = prefix + " Test error.";
            ValidatingEventInterceptor sut = new ValidatingEventInterceptor(List.of(rejecting("test.code", message)), messageSource);

            assertThat(sut.preHandle(context(), eventRequest(EVENT)), is(false));
            assertThat(responses.getFirst().getOk().getMessage(), is(message));
        }
    }

    @Test
    void itShouldAddPrefixForUnknownPrefix() {
        ValidatingEventInterceptor sut = new ValidatingEventInterceptor(List.of(rejecting("test.code", "unknown: nope")), messageSource);

        assertThat(sut.preHandle(context(), eventRequest(EVENT)), is(false));
        assertThat(responses.getFirst().getOk().getMessage(), is("invalid: unknown: nope"));
    }

    @Test
    void itShouldKeepAllStandardizedPrefixes() {
        List<String> prefixes = List.of("duplicate", "pow", "blocked", "rate-limited", "invalid", "restricted", "mute", "error", "auth-required");
        for (String prefix : prefixes) {
            responses.clear();
            String message = "%s: test".formatted(prefix);
            ValidatingEventInterceptor sut = new ValidatingEventInterceptor(List.of(rejecting("test.code", message)), messageSource);

            assertThat(sut.preHandle(context(), eventRequest(EVENT)), is(false));
            assertThat(responses.getFirst().getOk().getMessage(), is(message));
        }
    }

    @Test
    void itShouldResolveMessageFromMessageSource() {
        messageSource.addMessage("test.code", Locale.getDefault(), "Resolved message.");
        ValidatingEventInterceptor sut = new ValidatingEventInterceptor(List.of(rejecting("test.code", "Default message.")), messageSource);

        assertThat(sut.preHandle(context(), eventRequest(EVENT)), is(false));
        assertThat(responses.getFirst().getOk().getMessage(), is("invalid: Resolved message."));
    }

    @Test
    void itShouldStopAtFirstFailingValidator() {
        AtomicInteger counter = new AtomicInteger();
        ValidatingEventInterceptor sut = new ValidatingEventInterceptor(List.of(
                counting(counter),
                rejecting("first", "First error."),
                rejecting("second", "Second error."),
                counting(counter)
        ), messageSource);

        assertThat(sut.preHandle(context(), eventRequest(EVENT)), is(false));
        assertThat(counter.get(), is(1));
        assertThat(responses, hasSize(1));
        assertThat(responses.getFirst().getOk().getMessage(), is("invalid: First error."));
    }

    @Test
    void itShouldReportFirstErrorOfSingleValidator() {
        EventValidator multipleErrors = (Event event, Errors errors) -> {
            errors.rejectValue("content", "first", "First error.");
            errors.rejectValue("kind", "second", "Second error.");
        };
        ValidatingEventInterceptor sut = new ValidatingEventInterceptor(List.of(multipleErrors), messageSource);

        assertThat(sut.preHandle(context(), eventRequest(EVENT)), is(false));
        assertThat(responses, hasSize(1));
        assertThat(responses.getFirst().getOk().getMessage(), is("invalid: First error."));
    }

    @Test
    void itShouldValidateEventOfAuthRequest() {
        ValidatingEventInterceptor sut = new ValidatingEventInterceptor(List.of(rejecting("test.code", "Test error.")), messageSource);
        Request auth = Request.newBuilder()
                .setAuth(AuthRequest.newBuilder().setEvent(EVENT).build())
                .build();

        assertThat(sut.preHandle(context(), auth), is(false));
        assertThat(responses, hasSize(1));
        assertThat(responses.getFirst().getOk().getEventId(), is(EVENT.getId()));
        assertThat(responses.getFirst().getOk().getSuccess(), is(false));
    }

    @Test
    void itShouldIgnoreOtherRequests() {
        EventValidator validator = mock(EventValidator.class);
        ValidatingEventInterceptor sut = new ValidatingEventInterceptor(List.of(validator), messageSource);
        NostrRequestContext context = mock(NostrRequestContext.class);

        Request req = Request.newBuilder().setReq(ReqRequest.newBuilder().setId("sub0").build()).build();
        Request close = Request.newBuilder().setClose(CloseRequest.newBuilder().setId("sub0").build()).build();

        assertThat(sut.preHandle(context, req), is(true));
        assertThat(sut.preHandle(context, close), is(true));
        verifyNoInteractions(validator, context);
    }
}
