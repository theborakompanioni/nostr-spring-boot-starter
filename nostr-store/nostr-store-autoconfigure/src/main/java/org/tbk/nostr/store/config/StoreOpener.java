package org.tbk.nostr.store.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.BeanFactoryUtils;
import org.springframework.beans.factory.NoUniqueBeanDefinitionException;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.config.NamedBeanHolder;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.util.StringUtils;
import org.tbk.nostr.store.EventStore;
import org.tbk.nostr.store.StoreException;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;

/**
 * Finds the database of the store, and opens the store there.
 */
final class StoreOpener {
    private static final Logger log = LoggerFactory.getLogger(StoreOpener.class);

    private static final String OWN_DATABASE = "set 'org.tbk.nostr.store.url' to store events in a database of their own, e.g. 'jdbc:sqlite:nostr.db'";

    private final NostrStoreProperties properties;
    private final ConfigurableListableBeanFactory beanFactory;
    private final List<StoreEngine> engines;
    // where events are stored, as shown to humans: without credentials
    private String place = "the database";

    StoreOpener(NostrStoreProperties properties, ConfigurableListableBeanFactory beanFactory, List<StoreEngine> engines) {
        this.properties = properties;
        this.beanFactory = beanFactory;
        this.engines = engines;
    }

    /**
     * @throws StoreSetupException if the store cannot work with its configuration
     * @throws StoreException      if the store cannot be opened now
     */
    EventStore open() {
        try {
            return openConfigured();
        } catch (StoreSetupException e) {
            throw e;
        } catch (Exception e) {
            throw new StoreException("Could not open the nostr store in %s: %s".formatted(place, e.getMessage()), e);
        }
    }

    private EventStore openConfigured() throws SQLException {
        boolean ownDatabase = StringUtils.hasText(properties.url());
        if (ownDatabase && StringUtils.hasText(properties.dataSource())) {
            throw new StoreSetupException("Events are stored in one place: set either 'org.tbk.nostr.store.url' or 'org.tbk.nostr.store.data-source', not both");
        }
        EventStore store = ownDatabase ? openOwnDatabase(properties.url()) : openDatabaseOfTheApplication();
        log.info("Nostr events are stored in {}.", place);
        return store;
    }

    private EventStore openOwnDatabase(String url) {
        // settings may contain a password
        String address = url.split("\\?", 2)[0];
        String productName;
        if (url.startsWith("jdbc:sqlite:")) {
            productName = SqliteStoreEngine.PRODUCT_NAME;
        } else if (url.startsWith("jdbc:postgresql:")) {
            if (address.contains("@")) {
                // the driver takes them for a part of the host, and shows them in errors
                throw new StoreSetupException("'org.tbk.nostr.store.url' must not contain credentials: set 'org.tbk.nostr.store.username' and 'org.tbk.nostr.store.password'");
            }
            productName = PostgresStoreEngine.PRODUCT_NAME;
        } else {
            throw new StoreSetupException("The nostr store supports postgres and sqlite: 'org.tbk.nostr.store.url' must start with 'jdbc:postgresql:' or 'jdbc:sqlite:'");
        }
        place = "the database of 'org.tbk.nostr.store.url' (" + address + ")";
        return engine(productName).open(url, properties.username(), properties.password());
    }

    private EventStore openDatabaseOfTheApplication() throws SQLException {
        NamedBeanHolder<DataSource> bean = dataSource();
        DataSource dataSource = bean.getBeanInstance();
        place = "the database of the application (bean '" + bean.getBeanName() + "')";
        // the transactions of the application are bound to its target
        while (dataSource instanceof TransactionAwareDataSourceProxy proxy) {
            dataSource = Objects.requireNonNull(proxy.getTargetDataSource());
        }
        String productName;
        try (Connection connection = dataSource.getConnection()) {
            productName = connection.getMetaData().getDatabaseProductName();
        }
        place = "the database of the application (" + productName + ", bean '" + bean.getBeanName() + "')";
        return engine(productName).open(dataSource);
    }

    private NamedBeanHolder<DataSource> dataSource() {
        List<String> names = List.of(BeanFactoryUtils.beanNamesForTypeIncludingAncestors(beanFactory, DataSource.class));
        if (StringUtils.hasText(properties.dataSource())) {
            if (!names.contains(properties.dataSource())) {
                throw new StoreSetupException("There is no DataSource bean '%s' ('org.tbk.nostr.store.data-source'), only: %s"
                        .formatted(properties.dataSource(), names));
            }
            return new NamedBeanHolder<>(properties.dataSource(), beanFactory.getBean(properties.dataSource(), DataSource.class));
        }
        if (names.isEmpty()) {
            throw new StoreSetupException("There is no database to store events in: %s, or use the one of the application ('spring-boot-starter-jdbc' and 'spring.datasource.url')"
                    .formatted(OWN_DATABASE));
        }
        try {
            return beanFactory.resolveNamedBean(DataSource.class);
        } catch (NoUniqueBeanDefinitionException e) {
            throw new StoreSetupException("The application has several databases and none of them is the primary one: set 'org.tbk.nostr.store.data-source' to one of %s, or %s"
                    .formatted(names, OWN_DATABASE));
        }
    }

    private StoreEngine engine(String productName) {
        return engines.stream()
                .filter(it -> it.productName().equals(productName))
                .findFirst()
                .orElseThrow(() -> new StoreSetupException(switch (productName) {
                    case SqliteStoreEngine.PRODUCT_NAME -> "The nostr store needs the module nostr-store-sqlite for SQLite, with HikariCP";
                    case PostgresStoreEngine.PRODUCT_NAME -> "The nostr store needs the module nostr-store-postgres for PostgreSQL, with HikariCP";
                    default -> "The nostr store supports postgres and sqlite, not %s: %s".formatted(productName, OWN_DATABASE);
                }));
    }
}
