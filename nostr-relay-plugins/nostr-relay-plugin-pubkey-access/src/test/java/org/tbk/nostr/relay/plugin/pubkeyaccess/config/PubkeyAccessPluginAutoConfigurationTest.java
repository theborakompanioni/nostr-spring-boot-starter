package org.tbk.nostr.relay.plugin.pubkeyaccess.config;

import com.google.common.base.Throwables;
import com.zaxxer.hikari.HikariDataSource;
import fr.acinq.bitcoin.XonlyPublicKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.relay.plugin.Decision;
import org.tbk.nostr.relay.plugin.PublishPolicy;
import org.tbk.nostr.relay.plugin.PublishRequest;
import org.tbk.nostr.relay.plugin.PubkeyAccess;
import org.tbk.nostr.relay.plugin.PubkeyAccessManager;
import org.tbk.nostr.relay.plugin.RelayInfo;
import org.tbk.nostr.relay.plugin.RelayInfoContributor;
import org.tbk.nostr.relay.plugin.jdbc.PluginJdbcAutoConfiguration;
import org.tbk.nostr.relay.plugin.pubkeyaccess.StaticPubkeyAccess;
import org.tbk.nostr.relay.plugin.pubkeyaccess.jdbc.JdbcPubkeyAccess;
import org.tbk.nostr.util.MorePublicKeys;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Duration;
import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.Mockito.*;

@ExtendWith(OutputCaptureExtension.class)
class PubkeyAccessPluginAutoConfigurationTest {

    private static final String PREFIX = "org.tbk.nostr.relay.plugin.pubkey-access.";

    private static final String HEX = "66b981cf8a15c68671d195dfabcd259b20dddc79f62f06fe578fe08258e7e0f8";

    private static final String NPUB = "npub17vvjdx582l5yaxmd4kfjtjm5jvlkf62f03xr4rmh2umpu78d74jqxhkuj6";

    private static final String NOBODY_ALLOWED = "No pubkey is allowed: nobody may publish events.";

    private static final Decision ACCEPTED = Decision.accept();

    private static final Decision BANNED = Decision.blocked("pubkey is banned.");

    private static final Decision NOT_ALLOWED = Decision.notAllowed("pubkey is not allowed.");

    @TempDir
    Path directory;

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    PubkeyAccessPluginAutoConfiguration.class,
                    PubkeyAccessNotEnabledAutoConfiguration.class,
                    AllowlistLegacyPropertiesAutoConfiguration.class));

    private final ApplicationContextRunner enabled = runner.withPropertyValues(PREFIX + "enabled=true");

    private ApplicationContextRunner database(String file) {
        return enabled.withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class, PluginJdbcAutoConfiguration.class))
                .withPropertyValues(
                        "spring.datasource.url=jdbc:sqlite:" + directory.resolve(file),
                        "spring.datasource.hikari.maximum-pool-size=1",
                        PREFIX + "source=database");
    }

    private static XonlyPublicKey key() {
        return SimpleSigner.random().getPublicKey();
    }

    private static Decision check(ApplicationContext context, XonlyPublicKey author) {
        PublishRequest request = mock(PublishRequest.class);
        when(request.author()).thenReturn(author);
        return context.getBean(PublishPolicy.class).check(request);
    }

    private static String rootCauseMessage(Throwable failure) {
        Throwable rootCause = Throwables.getRootCause(failure);
        if (rootCause instanceof BindValidationException e) {
            return e.getValidationErrors().getAllErrors().getFirst().getDefaultMessage();
        }
        return rootCause.getMessage();
    }

    @Test
    void itShouldBeOffByDefault() {
        runner.withPropertyValues(PREFIX + "allowed=" + HEX).run(context -> {
            assertThat(context.getStartupFailure(), is(nullValue()));
            assertThat(context.getBeansOfType(PubkeyAccess.class).values(), is(empty()));
            assertThat(context.getBeansOfType(PublishPolicy.class).values(), is(empty()));
            assertThat(context.getBeansOfType(RelayInfoContributor.class).values(), is(empty()));
        });
    }

    @Test
    void itShouldWarnIfConfiguredButNotEnabled(CapturedOutput output) {
        String warning = "org.tbk.nostr.relay.plugin.pubkey-access is configured, but not enabled: everyone may publish events.";

        runner.run(context -> assertThat(output.getAll(), not(containsString(warning))));
        runner.withPropertyValues(PREFIX + "enabled=false", PREFIX + "allowed=" + HEX)
                .run(context -> assertThat(output.getAll(), not(containsString(warning))));
        enabled.withPropertyValues(PREFIX + "allowed=" + HEX)
                .run(context -> assertThat(output.getAll(), not(containsString(warning))));

        runner.withPropertyValues(PREFIX + "allowed=" + HEX)
                .run(context -> assertThat(output.getAll(), containsString(warning)));
    }

    @Test
    void itShouldUseProperties(CapturedOutput output) {
        XonlyPublicKey banned = key();
        enabled.withPropertyValues(PREFIX + "allowed=" + NPUB + "," + HEX, PREFIX + "banned=" + banned.value.toHex()).run(context -> {
            assertThat(context.getStartupFailure(), is(nullValue()));
            assertThat(context.getBean(PubkeyAccess.class).allowed(), iterableWithSize(2));
            assertThat(check(context, MorePublicKeys.fromHex(HEX)), is(ACCEPTED));
            assertThat(check(context, banned), is(BANNED));
            assertThat(check(context, key()), is(NOT_ALLOWED));
            // read-only
            assertThat(context.getBeansOfType(PubkeyAccessManager.class).values(), is(empty()));
            assertThat(output.getOut(), not(containsString(NOBODY_ALLOWED)));
        });
    }

    @Test
    void itShouldAllowNobodyWithEmptyProperties(CapturedOutput output) {
        enabled.run(context -> {
            assertThat(context.getStartupFailure(), is(nullValue()));
            assertThat(check(context, key()), is(NOT_ALLOWED));
            assertThat(output.getOut(), containsString("WARN"));
            assertThat(output.getOut(), containsString(NOBODY_ALLOWED));
        });
    }

    @Test
    void itShouldBanInOpenMode(CapturedOutput output) {
        enabled.withPropertyValues(PREFIX + "mode=open", PREFIX + "banned=" + NPUB + "," + HEX).run(context -> {
            assertThat(context.getStartupFailure(), is(nullValue()));
            assertThat(check(context, MorePublicKeys.fromHex(HEX)), is(BANNED));
            assertThat(check(context, key()), is(ACCEPTED));
            assertThat(output.getOut(), not(containsString(NOBODY_ALLOWED)));
        });
    }

    @Test
    void itShouldRefuseAKeyBothAllowedAndBanned() {
        enabled.withPropertyValues(PREFIX + "allowed=" + HEX, PREFIX + "banned=" + HEX)
                .run(context -> assertThat(rootCauseMessage(context.getStartupFailure()),
                        is("pubkey is both allowed and banned: " + HEX)));
    }

    @Test
    void itShouldUseTheDatabase(CapturedOutput output) {
        database("database.db").run(context -> {
            assertThat(context.getStartupFailure(), is(nullValue()));
            assertThat(output.getOut(), containsString(NOBODY_ALLOWED));
            XonlyPublicKey pubkey = key();
            context.getBean(PubkeyAccessManager.class).allow(pubkey, null);
            assertThat(check(context, pubkey), is(ACCEPTED));

            JdbcTemplate jdbc = new JdbcTemplate(context.getBean(DataSource.class));
            assertThat(jdbc.queryForObject("SELECT count(*) FROM nostr_relay_plugin_pubkey_access_schema_history WHERE version = '1'", Integer.class), is(1));
        });
    }

    @Test
    void itShouldNotWaitForTheWriterOfSqlite() {
        database("busy.db?journal_mode=WAL").run(context -> {
            XonlyPublicKey allowed = key();
            context.getBean(PubkeyAccessManager.class).allow(allowed, null);

            try (Connection ignored = context.getBean(DataSource.class).getConnection()) {
                assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
                    assertThat(check(context, allowed), is(ACCEPTED));
                    assertThat(check(context, key()), is(NOT_ALLOWED));
                    assertThat(context.getBean(PubkeyAccess.class).allowed(), contains(allowed));
                });
            }
        });
    }

    @Test
    void itShouldLookUpWithinTheTransaction() {
        database("transaction.db?journal_mode=WAL").run(context -> {
            XonlyPublicKey pubkey = key();
            TransactionTemplate transaction = new TransactionTemplate(new DataSourceTransactionManager(context.getBean(DataSource.class)));

            transaction.executeWithoutResult(status -> {
                context.getBean(PubkeyAccessManager.class).allow(pubkey, null);
                assertThat(check(context, pubkey), is(ACCEPTED));
                status.setRollbackOnly();
            });

            assertThat(check(context, pubkey), is(NOT_ALLOWED));
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"allowed", "banned"})
    void itShouldRefuseKeysInPropertiesWithDatabase(String property) {
        database("both.db").withPropertyValues(PREFIX + property + "=" + HEX)
                .run(context -> assertThat(rootCauseMessage(context.getStartupFailure()),
                        is(property + " must be empty with source database")));
    }

    @Test
    void itShouldRequireADataSourceForTheDatabase() {
        enabled.withPropertyValues(PREFIX + "source=database")
                .run(context -> assertThat(context.getStartupFailure(), is(notNullValue())));
    }

    @ParameterizedTest
    @ValueSource(strings = {"restricted", "open"})
    void itShouldNotTouchTheSchemaIfToldSo(String mode) {
        database("untouched.db").withPropertyValues(PREFIX + "mode=" + mode, PREFIX + "database.initialize-schema=false").run(context -> {
            // without migration the table is missing: it cannot be read
            assertThat(rootCauseMessage(context.getStartupFailure()), containsString("nostr_relay_plugin_pubkey_access"));
            try (HikariDataSource dataSource = new HikariDataSource()) {
                dataSource.setJdbcUrl("jdbc:sqlite:" + directory.resolve("untouched.db"));
                JdbcTemplate jdbc = new JdbcTemplate(dataSource);
                assertThat(jdbc.queryForList("SELECT name FROM sqlite_master WHERE type = 'table'"), is(empty()));
            }
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"properties", "database"})
    void itShouldUseACustomPubkeyAccess(String source) {
        XonlyPublicKey allowed = key();
        PubkeyAccess custom = new StaticPubkeyAccess(List.of(allowed), List.of());
        database("custom.db").withPropertyValues(PREFIX + "source=" + source)
                .withBean("myPubkeyAccess", PubkeyAccess.class, () -> custom)
                .run(context -> {
                    assertThat(context.getStartupFailure(), is(nullValue()));
                    assertThat(context.getBean(PubkeyAccess.class), is(sameInstance(custom)));
                    assertThat(context.getBeansOfType(JdbcPubkeyAccess.class).values(), is(empty()));
                    assertThat(check(context, allowed), is(ACCEPTED));
                });
    }

    @Test
    void itShouldAdvertiseRestrictedWritesInRestrictedModeOnly() {
        RelayInfo relayInfo = mock(RelayInfo.class);

        enabled.withPropertyValues(PREFIX + "mode=open").run(context -> {
            context.getBeansOfType(RelayInfoContributor.class).values().forEach(it -> it.contribute(relayInfo));
            verifyNoInteractions(relayInfo);
        });
        enabled.run(context -> {
            context.getBean(RelayInfoContributor.class).contribute(relayInfo);
            verify(relayInfo).restrictedWrites();
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"org.tbk.nostr.plugin.allowlist.allowed[0]=" + HEX, "org.tbk.nostr.relay.plugin.allowlist.enabled=true"})
    void itShouldFailOnFormerProperties(String property) {
        runner.withPropertyValues(property)
                .run(context -> assertThat(rootCauseMessage(context.getStartupFailure()),
                        containsString("org.tbk.nostr.relay.plugin.pubkey-access")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"allowed", "banned"})
    void itShouldRefuseInvalidKeys(String property) {
        enabled.withPropertyValues(PREFIX + property + "=npub1_invalidnpub")
                .run(context -> assertThat(rootCauseMessage(context.getStartupFailure()), is("Error while parsing pubkey")));
        enabled.withPropertyValues(PREFIX + property + "=0000000000000000000005dfabcd259b20dddc79f62f06fe578fe08258e7e0f8")
                .run(context -> assertThat(rootCauseMessage(context.getStartupFailure()), is("Value must be a valid public key")));
    }

    @Test
    void itShouldRefuseAnUnsupportedDatabase() throws Exception {
        DataSource dataSource = mock(DataSource.class, RETURNS_DEEP_STUBS);
        when(dataSource.getConnection().getMetaData().getDatabaseProductName()).thenReturn("H2");
        enabled.withConfiguration(AutoConfigurations.of(PluginJdbcAutoConfiguration.class)).withBean(DataSource.class, () -> dataSource)
                .withPropertyValues(PREFIX + "source=database")
                .run(context -> assertThat(rootCauseMessage(context.getStartupFailure()),
                        is("Plugins support postgres and sqlite, not: H2")));
    }

    @Test
    void itShouldBeOffWithTheRelay() {
        enabled.withPropertyValues("org.tbk.nostr.relay.enabled=false").run(context -> {
            assertThat(context.getBeansOfType(PubkeyAccessPluginAutoConfiguration.class).isEmpty(), is(true));
            assertThat(context.getBeansOfType(PubkeyAccessNotEnabledAutoConfiguration.class).isEmpty(), is(true));
        });
    }
}
