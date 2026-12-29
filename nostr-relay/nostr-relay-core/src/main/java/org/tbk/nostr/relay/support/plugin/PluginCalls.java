package org.tbk.nostr.relay.support.plugin;

import lombok.extern.slf4j.Slf4j;

import java.util.function.Supplier;

import static java.util.Objects.requireNonNull;

/**
 * Names the plugin in the log if it fails: whoever handles the exception does not know it.
 * The stack trace is logged on debug level only: clients may cause failures with every message.
 */
@Slf4j
final class PluginCalls {

    private PluginCalls() {
        throw new UnsupportedOperationException();
    }

    static <T> T call(Object plugin, Supplier<T> call) {
        try {
            return requireNonNull(call.get(), "plugins must not answer with null");
        } catch (RuntimeException e) {
            log.warn("Plugin failed: {}: {}", plugin.getClass().getName(), e.toString());
            log.debug("Stack trace of failed plugin {}", plugin.getClass().getName(), e);
            throw e;
        }
    }
}
