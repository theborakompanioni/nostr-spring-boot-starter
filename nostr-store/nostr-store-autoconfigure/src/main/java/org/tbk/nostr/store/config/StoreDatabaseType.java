package org.tbk.nostr.store.config;

/**
 * The engines the store runs on.
 */
public enum StoreDatabaseType {
    POSTGRES,
    SQLITE;

    /**
     * @throws IllegalArgumentException if the url names another engine
     */
    public static StoreDatabaseType fromUrl(String url) {
        if (url != null && url.startsWith("jdbc:postgresql:")) {
            return POSTGRES;
        }
        if (url != null && url.startsWith("jdbc:sqlite:")) {
            return SQLITE;
        }
        throw new IllegalArgumentException("The nostr store supports postgres and sqlite, not: " + url);
    }
}
