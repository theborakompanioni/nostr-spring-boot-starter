package org.tbk.nostr.relay.config;

import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;

/**
 * Shows a {@link NostrRelaySetupException} instead of a stacktrace.
 */
class NostrRelaySetupFailureAnalyzer extends AbstractFailureAnalyzer<NostrRelaySetupException> {

    @Override
    protected FailureAnalysis analyze(Throwable rootFailure, NostrRelaySetupException cause) {
        return new FailureAnalysis("The nostr relay cannot start: " + cause.getProblem() + ".", cause.getAction() + ".", cause);
    }
}
