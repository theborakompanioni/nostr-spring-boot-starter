package org.tbk.nostr.store.config;

import com.zaxxer.hikari.HikariDataSource;
import org.postgresql.ds.common.BaseDataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.tbk.nostr.store.EventStore;
import org.tbk.nostr.store.StoreConfig;
import org.tbk.nostr.store.postgres.HikariListenerConnections;
import org.tbk.nostr.store.postgres.PostgresEventStores;
import org.tbk.nostr.store.postgres.PostgresListenerConnections;
import org.tbk.nostr.store.postgres.PostgresStoreSettings;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.Callable;

/**
 * Uses the application's datasource, and one more connection that listens for the events of other processes: opened by
 * the {@link PostgresListenerConnections} bean if there is one, else beside a Hikari pool with all its settings. A
 * connection of another pool would stay taken: only if live delivery is asked for.
 */
final class PostgresStoreEngine implements StoreEngine {
    private static final Logger log = LoggerFactory.getLogger(PostgresStoreEngine.class);

    static final String PRODUCT_NAME = "PostgreSQL";

    // flyway takes two connections at a time
    private static final int MIGRATION_CONNECTIONS = 2;

    private final NostrStoreProperties properties;
    private final StoreConfig config;
    private final PostgresStoreSettings settings;
    private final ObjectProvider<PostgresListenerConnections> listenerConnections;

    PostgresStoreEngine(NostrStoreProperties properties, StoreConfig config, PostgresStoreSettings settings,
                        ObjectProvider<PostgresListenerConnections> listenerConnections) {
        this.properties = properties;
        this.config = config;
        this.settings = settings;
        this.listenerConnections = listenerConnections;
    }

    @Override
    public String productName() {
        return PRODUCT_NAME;
    }

    @Override
    public EventStore open(String url, String username, String password) {
        int poolSize = properties.maxConnections() != null ? properties.maxConnections() : PostgresEventStores.DEFAULT_POOL_SIZE;
        return PostgresEventStores.open(url, username, password, config, settings, poolSize);
    }

    @Override
    public EventStore open(DataSource dataSource) throws SQLException {
        PostgresListenerConnections custom = listenerConnections.getIfAvailable();
        if (!settings.liveDelivery() || custom != null) {
            return open(dataSource, custom, settings, () -> {
            });
        }
        HikariDataSource pool = Pools.hikari(dataSource);
        if (pool != null) {
            HikariListenerConnections beside = new HikariListenerConnections(pool);
            return open(dataSource, beside, settings, beside::close);
        }
        if (!isUnpooled(dataSource) && !Boolean.TRUE.equals(properties.postgres().liveDelivery())) {
            log.warn("Events of other processes on the database are not received: listening for them would take a connection of {} for good. "
                     + "Define a PostgresListenerConnections bean, or set 'org.tbk.nostr.store.postgres.live-delivery' to true if that is fine, or to false.",
                    dataSource.getClass().getName());
            return open(dataSource, null, settings.withLiveDelivery(false), () -> {
            });
        }
        return open(dataSource, dataSource::getConnection, settings, () -> {
        });
    }

    private EventStore open(DataSource dataSource, Callable<Connection> listener, PostgresStoreSettings effective, Runnable onClose) throws SQLException {
        if (config.initializeSchema()) {
            migrate(dataSource);
        }
        StoreConfig migrated = config.toBuilder().initializeSchema(false).build();
        return PostgresEventStores.open(Pools.limit(dataSource, properties.maxConnections()), listener, migrated, effective, onClose,
                it -> new TransactionalConnectionSource(it, dataSource, TransactionalConnectionSource.Engine.POSTGRES,
                        PostgresEventStores.queryTimeoutSeconds(config.queryTimeoutMs())));
    }

    private static void migrate(DataSource dataSource) throws SQLException {
        HikariDataSource pool = Pools.hikari(dataSource);
        if (pool != null && pool.getMaximumPoolSize() < MIGRATION_CONNECTIONS) {
            try (HikariDataSource beside = new HikariDataSource()) {
                pool.copyStateTo(beside);
                beside.setPoolName("NostrStorePostgresMigration");
                beside.setMaximumPoolSize(MIGRATION_CONNECTIONS);
                PostgresEventStores.migrate(beside);
            }
        } else {
            PostgresEventStores.migrate(dataSource);
        }
    }

    private static boolean isUnpooled(DataSource dataSource) {
        return dataSource instanceof BaseDataSource || Pools.isUnpooled(dataSource);
    }
}
