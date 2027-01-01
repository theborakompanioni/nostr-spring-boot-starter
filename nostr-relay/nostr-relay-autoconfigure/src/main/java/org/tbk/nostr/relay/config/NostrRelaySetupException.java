package org.tbk.nostr.relay.config;

/**
 * The relay cannot work with the configuration of the application.
 */
public class NostrRelaySetupException extends IllegalStateException {
    private final String problem;
    private final String action;

    /**
     * @param problem what is wrong
     * @param action  what to do
     */
    public NostrRelaySetupException(String problem, String action) {
        super(problem + ": " + action);
        this.problem = problem;
        this.action = action;
    }

    public String getProblem() {
        return problem;
    }

    public String getAction() {
        return action;
    }
}
