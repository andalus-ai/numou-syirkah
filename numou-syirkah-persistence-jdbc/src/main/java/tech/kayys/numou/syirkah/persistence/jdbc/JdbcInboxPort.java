package tech.kayys.numou.syirkah.persistence.jdbc;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Objects;

/**
 * Transactional consumer inbox. The supplied handler must perform its durable
 * business writes using the provided connection so deduplication and effects commit together.
 */
public final class JdbcInboxPort {
    private final DataSource dataSource;

    public JdbcInboxPort(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
    }

    public boolean processOnce(String tenantId, String companyId, String consumerName,
                               String eventId, TransactionalHandler handler) {
        Objects.requireNonNull(handler, "handler");
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            setScope(connection, tenantId, companyId);
            try {
                boolean firstDelivery;
                try (PreparedStatement statement = connection.prepareStatement("""
                        INSERT INTO syirkah_inbox (tenant_id, company_id, consumer_name, event_id)
                        VALUES (?, ?, ?, ?)
                        ON CONFLICT DO NOTHING
                        """)) {
                    statement.setString(1, tenantId);
                    statement.setString(2, companyId);
                    statement.setString(3, consumerName);
                    statement.setString(4, eventId);
                    firstDelivery = statement.executeUpdate() == 1;
                }
                if (firstDelivery) handler.handle(connection);
                connection.commit();
                return firstDelivery;
            } catch (Exception | Error failure) {
                connection.rollback();
                if (failure instanceof RuntimeException runtime) throw runtime;
                if (failure instanceof Error error) throw error;
                throw new PersistenceException("Consumer event handling failed; inbox insert rolled back", failure);
            }
        } catch (SQLException failure) {
            throw new PersistenceException("Unable to execute Syirkah inbox transaction", failure);
        }
    }

    private static void setScope(Connection connection, String tenantId, String companyId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT set_config('app.tenant_id', ?, true), set_config('app.company_id', ?, true)")) {
            statement.setString(1, tenantId);
            statement.setString(2, companyId);
            statement.execute();
        }
    }

    @FunctionalInterface
    public interface TransactionalHandler {
        void handle(Connection connection) throws Exception;
    }

    public static final class PersistenceException extends RuntimeException {
        public PersistenceException(String message, Throwable cause) { super(message, cause); }
    }
}
