package org.tbk.nostr.relay.config.nip62;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.tbk.nostr.store.StoreConfig;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

@ExtendWith(OutputCaptureExtension.class)
class Nip62StoreAutoConfigurationTest {
    private static final String WARNING = "the store applies requests to vanish, but the relay does not check them";

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(Nip62AutoConfiguration.class, Nip62StoreAutoConfiguration.class));

    private static StoreConfig store(boolean vanishEnabled) {
        return StoreConfig.builder().vanishEnabled(vanishEnabled).build();
    }

    @Test
    void itShouldWarnIfTheStoreAppliesUncheckedRequests(CapturedOutput output) {
        runner.withBean(StoreConfig.class, () -> store(true)).run(context -> {
            assertThat(context.getStartupFailure(), is(nullValue()));
            assertThat(output.getOut(), containsString("WARN"));
            assertThat(output.getOut(), containsString(WARNING));
        });
    }

    @Test
    void itShouldNotWarnIfRequestsAreChecked(CapturedOutput output) {
        runner.withBean(StoreConfig.class, () -> store(true)).withPropertyValues("org.tbk.nostr.nip62.enabled=true").run(context -> {
            assertThat(context.getStartupFailure(), is(nullValue()));
            assertThat(output.getOut(), not(containsString(WARNING)));
        });
    }

    @Test
    void itShouldNotWarnIfTheStoreDoesNotApplyRequests(CapturedOutput output) {
        runner.withBean(StoreConfig.class, () -> store(false)).run(context -> {
            assertThat(context.getStartupFailure(), is(nullValue()));
            assertThat(output.getOut(), not(containsString(WARNING)));
        });
    }

    @Test
    void itShouldNotWarnWithoutStore(CapturedOutput output) {
        runner.run(context -> {
            assertThat(context.getStartupFailure(), is(nullValue()));
            assertThat(output.getOut(), not(containsString(WARNING)));
        });
    }
}
