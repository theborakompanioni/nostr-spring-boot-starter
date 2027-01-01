package org.tbk.nostr.relay.config.nip62;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.validation.BindException;
import org.springframework.validation.ValidationUtils;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.TagValue;
import org.tbk.nostr.relay.nip62.interceptor.VanishRequestInterceptor;
import org.tbk.nostr.relay.nip62.validation.VanishRequestValidator;
import org.tbk.nostr.relay.validation.EventValidator;
import org.tbk.nostr.relay.validation.VanishRequestUnsupportedValidator;

import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

@ExtendWith(OutputCaptureExtension.class)
class Nip62AutoConfigurationTest {
    private static final Event ELSEWHERE = Event.newBuilder().setKind(62)
            .addTags(TagValue.newBuilder().setName("relay").addValues("wss://elsewhere.example.com"))
            .build();

    private static final Event ALL_RELAYS = Event.newBuilder().setKind(62)
            .addTags(TagValue.newBuilder().setName("relay").addValues("ALL_RELAYS"))
            .build();

    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(Nip62AutoConfiguration.class));

    private static boolean accepts(EventValidator validator, Event event) {
        BindException errors = new BindException(event, "event");
        ValidationUtils.invokeValidator(validator, event, errors);
        return !errors.hasErrors();
    }

    @Test
    void itShouldRefuseRequestsByDefault() {
        runner.run(context -> {
            assertThat(context.getStartupFailure(), is(nullValue()));
            assertThat(context.getBeansOfType(VanishRequestValidator.class).values(), is(empty()));
            assertThat(accepts(context.getBean(VanishRequestUnsupportedValidator.class), ALL_RELAYS), is(false));
        });
    }

    @Test
    void itShouldNotRefuseRequestsIfTheyAreChecked() {
        runner.withPropertyValues("org.tbk.nostr.nip62.enabled=true").run(context -> {
            assertThat(context.getStartupFailure(), is(nullValue()));
            assertThat(context.getBeansOfType(VanishRequestUnsupportedValidator.class).values(), is(empty()));
        });
        runner.withBean(VanishRequestValidator.class, () -> new VanishRequestValidator(List.of())).run(context -> {
            assertThat(context.getStartupFailure(), is(nullValue()));
            assertThat(context.getBeansOfType(VanishRequestUnsupportedValidator.class).values(), is(empty()));
        });
    }

    @Test
    void itShouldNotPassOnAcceptedRequests() {
        runner.withPropertyValues("org.tbk.nostr.nip62.enabled=true").run(context ->
                assertThat(context.getBeansOfType(VanishRequestInterceptor.class).values(), hasSize(1)));
        runner.withBean(VanishRequestValidator.class, () -> new VanishRequestValidator(List.of())).run(context ->
                assertThat(context.getBeansOfType(VanishRequestInterceptor.class).values(), hasSize(1)));
    }

    @Test
    void itShouldWarnIfOnlyRequestsToAllRelaysAreApplied(CapturedOutput output) {
        runner.withPropertyValues("org.tbk.nostr.nip62.enabled=true").run(context -> {
            assertThat(context.getStartupFailure(), is(nullValue()));
            assertThat(accepts(context.getBean(VanishRequestValidator.class), ELSEWHERE), is(false));
            assertThat(accepts(context.getBean(VanishRequestValidator.class), ALL_RELAYS), is(true));
            assertThat(output.getOut(), containsString("WARN"));
            assertThat(output.getOut(), containsString("Only requests to vanish addressed to all relays are applied."));
        });
    }

    @Test
    void itShouldUseTheHostsOfTheRelay(CapturedOutput output) {
        runner.withPropertyValues("org.tbk.nostr.nip62.enabled=true", "org.tbk.nostr.relay.hosts=relay.example.org").run(context -> {
            assertThat(context.getStartupFailure(), is(nullValue()));
            assertThat(accepts(context.getBean(VanishRequestValidator.class), ELSEWHERE), is(false));
            assertThat(output.getOut(), not(containsString("Only requests to vanish addressed to all relays")));
            assertThat(output.getOut(), containsString("[relay.example.org]"));
        });
    }
}
