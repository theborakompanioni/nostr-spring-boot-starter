package org.tbk.nostr.store.config;

/**
 * The store cannot work with its configuration: trying again does not help.
 */
final class StoreSetupException extends RuntimeException {

    /**
     * @param message what is wrong, and what to do
     */
    StoreSetupException(String message) {
        super(message);
    }
}
