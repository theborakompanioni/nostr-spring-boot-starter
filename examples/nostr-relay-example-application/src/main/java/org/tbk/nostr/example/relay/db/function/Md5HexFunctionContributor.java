package org.tbk.nostr.example.relay.db.function;

import org.hibernate.boot.model.FunctionContributions;
import org.hibernate.boot.model.FunctionContributor;
import org.hibernate.dialect.PostgreSQLDialect;
import org.hibernate.dialect.function.StandardSQLFunction;
import org.hibernate.type.StandardBasicTypes;

/**
 * Registers postgres' {@code md5(text)} (returning the hex encoded hash as text) as {@link #FUNC_MD5_HEX}.
 *
 * <p>Hibernate's builtin {@code md5} renders as {@code decode(md5(...), 'hex')} (returning {@code bytea}), which does
 * not match the expression index {@code md5(value0)}. Registered via SPI, so it is available with any postgres dialect.
 */
public class Md5HexFunctionContributor implements FunctionContributor {

    public static final String FUNC_MD5_HEX = "md5_hex";

    @Override
    public void contributeFunctions(FunctionContributions functionContributions) {
        if (functionContributions.getDialect() instanceof PostgreSQLDialect) {
            functionContributions.getFunctionRegistry().register(FUNC_MD5_HEX, new StandardSQLFunction("md5", StandardBasicTypes.STRING));
        }
    }
}
