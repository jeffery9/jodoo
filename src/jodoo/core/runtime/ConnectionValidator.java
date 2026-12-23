package jodoo.core.runtime;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

/** Package-private connection health check via JDBC isValid or a validation query. */
final class ConnectionValidator {
    private final String query;
    private final int timeoutSec;

    ConnectionValidator(PoolConfig cfg) {
        this.query = cfg.validationQuery;
        this.timeoutSec = cfg.validationTimeoutSec;
    }

    boolean isValid(Connection c) {
        try {
            if (query != null && !query.isBlank()) {
                try (Statement st = c.createStatement()) {
                    st.execute(query);
                }
                return true;
            }
            return c.isValid(timeoutSec);
        } catch (SQLException e) {
            return false;
        }
    }
}
