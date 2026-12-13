package org.tbk.nostr.relay.config.nip62;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.validation.BindException;
import org.springframework.validation.ValidationUtils;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.TagValue;
import org.tbk.nostr.relay.nip62.validation.VanishRequestValidator;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

@ExtendWith(OutputCaptureExtension.class)
class Nip62AutoConfigurationTest {
    private static final Event ELSEWHERE = Event.newBuilder().setKind(62)
            .addTags(TagValue.newBuilder().setName("relay").addValues("wss://elsewhere.example.com"))
            .build();

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(Nip62AutoConfiguration.class));

    private static boolean accepts(VanishRequestValidator validator, Event event) {
        BindException errors = new BindException(event, "event");
        ValidationUtils.invokeValidator(validator, event, errors);
        return !errors.hasErrors();
    }

    @Test
    void itShouldNotBeActiveByDefault() {
        runner.run(context -> {
            assertThat(context.getStartupFailure(), is(nullValue()));
            assertThat(context.getBeansOfType(VanishRequestValidator.class).values(), is(empty()));
        });
    }

    @Test
    void itShouldWarnIfEveryRequestIsApplied(CapturedOutput output) {
        runner.withPropertyValues("org.tbk.nostr.nip62.enabled=true").run(context -> {
            assertThat(context.getStartupFailure(), is(nullValue()));
            assertThat(accepts(context.getBean(VanishRequestValidator.class), ELSEWHERE), is(true));
            assertThat(output.getOut(), containsString("WARN"));
            assertThat(output.getOut(), containsString("Every request to vanish is applied, also those addressed to other relays."));
        });
    }

    @Test
    void itShouldUseTheHostsOfTheRelay(CapturedOutput output) {
        runner.withPropertyValues("org.tbk.nostr.nip62.enabled=true", "org.tbk.nostr.relay.hosts=relay.example.org").run(context -> {
            assertThat(context.getStartupFailure(), is(nullValue()));
            assertThat(accepts(context.getBean(VanishRequestValidator.class), ELSEWHERE), is(false));
            assertThat(output.getOut(), not(containsString("Every request to vanish is applied")));
            assertThat(output.getOut(), containsString("[relay.example.org]"));
        });
    }
}
