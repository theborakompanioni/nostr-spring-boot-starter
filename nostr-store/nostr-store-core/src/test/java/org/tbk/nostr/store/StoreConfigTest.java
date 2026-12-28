package org.tbk.nostr.store;

import org.junit.jupiter.api.Test;

import java.lang.reflect.RecordComponent;
import java.util.List;
import java.util.function.UnaryOperator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StoreConfigTest {

    @Test
    void itShouldUseTheMaximumAsLimitOfFiltersWithoutOne() {
        assertThat(StoreConfig.builder().maxLimit(7).build().defaultLimit()).isEqualTo(7);
        assertThat(StoreConfig.builder().maxLimit(7).defaultLimit(3).build().defaultLimit()).isEqualTo(3);
    }

    @Test
    void itShouldKeepEverySettingInItsBuilder() {
        StoreConfig config = StoreConfig.builder()
                .maxLimit(7).defaultLimit(3).maxRanges(11).queryTimeoutMs(13)
                .initializeSchema(false).applyVanishRequests(false).verifyId(false)
                .deletionRequestsExpire(false).strictTieOrder(true)
                .deleteChunkSize(17).vanishCheckIntervalMs(19).clock(() -> 23)
                .build();

        // none equals its default: a setting left out would be noticed
        StoreConfig defaults = StoreConfig.defaults();
        for (RecordComponent component : StoreConfig.class.getRecordComponents()) {
            assertThat(value(component, config)).as(component.getName()).isNotEqualTo(value(component, defaults));
        }
        assertThat(config.toBuilder().build()).isEqualTo(config);
    }

    private static Object value(RecordComponent component, StoreConfig config) {
        try {
            return component.getAccessor().invoke(config);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void itShouldRejectInvalidSettings() {
        assertThat(StoreConfig.builder().queryTimeoutMs(0).build().queryTimeoutMs()).isZero();

        List<UnaryOperator<StoreConfig.Builder>> invalid = List.of(
                it -> it.maxLimit(0),
                it -> it.defaultLimit(0),
                it -> it.maxLimit(10).defaultLimit(11),
                it -> it.maxRanges(0),
                it -> it.queryTimeoutMs(-1),
                it -> it.deleteChunkSize(0),
                it -> it.vanishCheckIntervalMs(0));
        for (UnaryOperator<StoreConfig.Builder> setting : invalid) {
            assertThatThrownBy(() -> setting.apply(StoreConfig.builder()).build()).isInstanceOf(IllegalArgumentException.class);
        }
    }
}
