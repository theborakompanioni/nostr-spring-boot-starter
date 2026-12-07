package org.tbk.nostr.example.relay.db.migration.postgres;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

import java.sql.PreparedStatement;
import java.util.List;

/**
 * Computes the tsvector of {@code event_nip50_meta_info} in a BEFORE INSERT trigger.
 *
 * <p>The former AFTER INSERT trigger updated the freshly inserted row, i.e. every insert wrote two row versions
 * (leaving a dead tuple behind for every row) and updated the indexes twice.
 */
@Component
public class V4__postgresql_nip50_before_insert_trigger extends BaseJavaMigration {

    @Override
    public void migrate(Context context) throws Exception {
        for (String sql : sql()) {
            try (PreparedStatement statement = context.getConnection().prepareStatement(sql)) {
                statement.execute();
            }
        }
    }

    private List<String> sql() {
        String sql1 = """
                DROP TRIGGER IF EXISTS after_insert_event_nip50_meta_info_trigger ON event_nip50_meta_info;
                """;

        String sql2 = """
                CREATE OR REPLACE FUNCTION update_event_nip50_meta_info_tsvector()
                      RETURNS TRIGGER AS $$
                      BEGIN
                          NEW.event_nip50_meta_info := to_tsvector(NEW.postgres_ts_config_cfgname::regconfig, coalesce(NEW.searchable_content, ''));
                          -- reset searchable_content to save disk space
                          NEW.searchable_content := '';
                          RETURN NEW;
                      END;
                      $$ LANGUAGE plpgsql;
                """;

        String sql3 = """
                CREATE TRIGGER before_insert_event_nip50_meta_info_trigger
                    BEFORE INSERT ON event_nip50_meta_info
                    FOR EACH ROW
                    EXECUTE FUNCTION update_event_nip50_meta_info_tsvector();
                """;

        return List.of(sql1, sql2, sql3);
    }
}
