package org.tbk.nostr.example.relay.db.function;

import org.hibernate.boot.model.FunctionContributions;
import org.hibernate.boot.model.FunctionContributor;
import org.hibernate.type.StandardBasicTypes;

/**
 * Registers {@link #FUNC_TAG_VALUE_PREFIX}: the first {@link #TAG_VALUE_PREFIX_LENGTH} characters of a tag value,
 * rendered as {@code substr(<value>, 1, 256)} (with inlined constants) on all databases.
 *
 * <p>Postgres indexes {@code event_tag(name, substr(value0, 1, 256))}: btree index entries are limited in size
 * (~2.7kb), i.e. {@code value0} itself cannot be indexed (events with larger tag values would be rejected). An
 * expression index is only used if the query contains the very same expression, which is why the constants must not
 * be bound as parameters. Registered via SPI, so it is available with any dialect.
 */
public class TagValuePrefixFunctionContributor implements FunctionContributor {

    public static final String FUNC_TAG_VALUE_PREFIX = "tag_value_prefix";

    /**
     * Must match the expression of the tag value index (see the migrations).
     */
    public static final int TAG_VALUE_PREFIX_LENGTH = 256;

    /**
     * The length of a tag name, compared with the literal {@code 1} by tag queries: the partial tag index
     * ({@code where length(name) = 1}) is only used if the query contains the very same condition.
     */
    public static final String FUNC_TAG_NAME_LENGTH = "tag_name_length";

    @Override
    public void contributeFunctions(FunctionContributions functionContributions) {
        functionContributions.getFunctionRegistry().registerPattern(
                FUNC_TAG_NAME_LENGTH,
                "length(?1)",
                functionContributions.getTypeConfiguration().getBasicTypeRegistry().resolve(StandardBasicTypes.INTEGER)
        );
        functionContributions.getFunctionRegistry().registerPattern(
                FUNC_TAG_VALUE_PREFIX,
                "substr(?1,1,%d)".formatted(TAG_VALUE_PREFIX_LENGTH),
                functionContributions.getTypeConfiguration().getBasicTypeRegistry().resolve(StandardBasicTypes.STRING)
        );
    }
}
