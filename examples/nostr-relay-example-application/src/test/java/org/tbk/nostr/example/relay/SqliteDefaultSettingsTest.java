package org.tbk.nostr.example.relay;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;
import org.tbk.nostr.store.sqlite.SqliteDataSources;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Properties;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

/**
 * Verifies that sqlite actually applies the settings of the default datasource url (application.yml).
 */
class SqliteDefaultSettingsTest {

    @TempDir
    Path tempDir;

    private static String defaultDatasourceUrl() {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application.yml"));
        Properties properties = yaml.getObject();
        return properties.getProperty("spring.datasource.url");
    }

    private static String pragma(Connection connection, String name) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery("PRAGMA " + name)) {
            resultSet.next();
            return resultSet.getString(1);
        }
    }

    @Test
    void itShouldApplyDurableSettings() throws SQLException {
        String url = defaultDatasourceUrl();
        String file = url.substring("jdbc:sqlite:".length(), url.indexOf('?'));
        String testUrl = url.replace(file, tempDir.resolve("test.db").toString());

        SqliteDataSources.initializeNewFile(testUrl);
        try (Connection connection = DriverManager.getConnection(testUrl)) {
            // FULL (2): committed transactions survive power loss
            assertThat(pragma(connection, "synchronous"), is("2"));
            assertThat(pragma(connection, "journal_mode"), is("wal"));
            assertThat(pragma(connection, "page_size"), is("32768"));
        }
    }
}
