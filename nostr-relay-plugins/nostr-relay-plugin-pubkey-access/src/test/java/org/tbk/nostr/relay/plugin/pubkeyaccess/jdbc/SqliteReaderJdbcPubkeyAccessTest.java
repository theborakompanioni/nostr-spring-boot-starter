package org.tbk.nostr.relay.plugin.pubkeyaccess.jdbc;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.tbk.nostr.relay.plugin.jdbc.PluginJdbcAutoConfiguration;
import org.tbk.nostr.relay.plugin.jdbc.PluginReads;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads through connections of their own.
 */
class SqliteReaderJdbcPubkeyAccessTest extends AbstractJdbcPubkeyAccessTest {

    private final List<AutoCloseable> resources = new ArrayList<>();

    @TempDir
    Path directory;

    @Override
    protected DataSource newDatabase() {
        HikariDataSource dataSource = new HikariDataSource();
        dataSource.setJdbcUrl("jdbc:sqlite:" + directory.resolve("pubkey-access.db") + "?journal_mode=WAL");
        dataSource.setMaximumPoolSize(1);
        resources.add(dataSource);
        return dataSource;
    }

    @Override
    protected PluginReads reads(DataSource dataSource) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        context.registerBean(DataSource.class, () -> dataSource, bean -> bean.setDestroyMethodName(""));
        context.register(PluginJdbcAutoConfiguration.class);
        context.refresh();
        resources.addFirst(context);
        return context.getBean(PluginReads.class);
    }

    @AfterEach
    void close() throws Exception {
        for (AutoCloseable resource : resources) {
            resource.close();
        }
    }
}
