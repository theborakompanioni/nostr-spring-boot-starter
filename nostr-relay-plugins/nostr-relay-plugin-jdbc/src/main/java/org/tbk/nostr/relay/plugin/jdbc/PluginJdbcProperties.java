package org.tbk.nostr.relay.plugin.jdbc;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Settings of the connections of plugins.
 *
 * @param sqliteReaderPoolSize the number of read-only connections shared by all plugins (sqlite files in WAL mode only)
 */
@ConfigurationProperties("org.tbk.nostr.relay.plugin.jdbc")
record PluginJdbcProperties(@DefaultValue("4") int sqliteReaderPoolSize) {

    PluginJdbcProperties {
        if (sqliteReaderPoolSize <= 0) {
            throw new IllegalArgumentException("sqlite-reader-pool-size must be positive");
        }
    }
}
