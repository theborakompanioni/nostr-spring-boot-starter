package org.tbk.nostr.store.config;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * Matches the engine named by {@code spring.datasource.url}.
 */
abstract class OnDatabaseType implements Condition {
    private final String prefix;

    OnDatabaseType(String prefix) {
        this.prefix = prefix;
    }

    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        String url = context.getEnvironment().getProperty("spring.datasource.url");
        return url != null && url.startsWith(prefix);
    }

    static final class Sqlite extends OnDatabaseType {
        Sqlite() {
            super("jdbc:sqlite:");
        }
    }

    static final class Postgres extends OnDatabaseType {
        Postgres() {
            super("jdbc:postgresql:");
        }
    }
}
