package org.tbk.nostr.store.postgres;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PostgresStoreSettingsTest {

    @Test
    void itShouldRejectNegativeSettings() {
        assertThat(new PostgresStoreSettings(true, 0, 0, 0).catchUpWindow()).isZero();

        assertThatThrownBy(() -> new PostgresStoreSettings(true, -1, 0, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PostgresStoreSettings(true, 0, -1, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PostgresStoreSettings(true, 0, 0, -1)).isInstanceOf(IllegalArgumentException.class);
    }
}
