package tech.kayys.numou.syirkah.persistence.jdbc;

import tech.kayys.numou.syirkah.application.governance.CalculationSnapshotStore;
import tech.kayys.numou.syirkah.domain.calculation.CalculationSnapshot;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** PostgreSQL adapter for immutable calculation snapshots and their provenance. */
public final class JdbcCalculationSnapshotStore implements CalculationSnapshotStore {
    private final DataSource dataSource;

    public JdbcCalculationSnapshotStore(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
    }

    @Override
    public StoreResult store(CalculationSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        if (!snapshot.hasValidContentHash())
            throw new IllegalArgumentException("calculation snapshot content hash is invalid");
        return transaction(snapshot.tenantId(), snapshot.companyId(), connection -> {
            // Calculation IDs are tenant-unique because Governance's subject reference
            // contains tenant + calculation ID, but no company ID.
            lock(connection, snapshot.tenantId(), snapshot.calculationId());
            SnapshotIdentity existing = findIdentity(connection, snapshot.tenantId(), snapshot.calculationId());
            if (existing != null) {
                if (!snapshot.companyId().equals(existing.companyId())
                        || !snapshot.contentHash().equals(existing.contentHash())) {
                    throw new SnapshotIdentityConflictException(
                            "tenant calculation identity already exists with different company or immutable content");
                }
                return StoreResult.ALREADY_STORED;
            }

            int inserted;
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO syirkah_calculation_snapshot
                    (tenant_id, company_id, calculation_id, agreement_id, agreement_revision,
                     source_close_id, period_start, period_end, source_cutoff_at, algorithm_id,
                     algorithm_version, sharia_policy_id, sharia_policy_version, currency_code,
                     currency_scale, net_result, result_type, loss_classification, content_hash)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT DO NOTHING
                    """)) {
                bindSnapshot(statement, snapshot);
                inserted = statement.executeUpdate();
            }
            if (inserted == 0) {
                SnapshotIdentity conflict = findIdentity(connection, snapshot.tenantId(), snapshot.calculationId());
                if (conflict == null
                        || !snapshot.companyId().equals(conflict.companyId())
                        || !snapshot.contentHash().equals(conflict.contentHash()))
                    throw new SnapshotIdentityConflictException(
                            "tenant-scoped calculation identity already exists with different company or immutable content");
                return StoreResult.ALREADY_STORED;
            }
            insertAllocations(connection, snapshot);
            insertEvidence(connection, snapshot);
            return StoreResult.STORED;
        });
    }

    @Override
    public Optional<CalculationSnapshot> find(String tenantId, String calculationId) {
        require(tenantId, "tenantId");
        require(calculationId, "calculationId");
        return transaction(tenantId, null, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT tenant_id, company_id, calculation_id, agreement_id, agreement_revision,
                           source_close_id, period_start, period_end, source_cutoff_at, algorithm_id,
                           algorithm_version, sharia_policy_id, sharia_policy_version, currency_code,
                           currency_scale, net_result, result_type, loss_classification, content_hash
                    FROM syirkah_calculation_snapshot
                    WHERE tenant_id = ? AND calculation_id = ?
                    """)) {
                statement.setString(1, tenantId);
                statement.setString(2, calculationId);
                try (ResultSet rows = statement.executeQuery()) {
                    if (!rows.next()) return Optional.empty();
                    CalculationSnapshot snapshot = readSnapshot(connection, rows);
                    if (!snapshot.hasValidContentHash())
                        throw new SnapshotCorruptionException("persisted calculation snapshot hash does not match its content");
                    if (rows.next())
                        throw new SnapshotCorruptionException("tenant calculation identity is not unique");
                    return Optional.of(snapshot);
                }
            }
        });
    }

    private static CalculationSnapshot readSnapshot(Connection connection, ResultSet row) throws SQLException {
        String tenant = row.getString("tenant_id");
        String company = row.getString("company_id");
        String calculation = row.getString("calculation_id");
        List<CalculationSnapshot.AllocationLine> allocations = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT party_id, amount, allocation_basis, allocation_ratio
                FROM syirkah_calculation_snapshot_allocation
                WHERE tenant_id = ? AND company_id = ? AND calculation_id = ?
                ORDER BY party_id
                """)) {
            statement.setString(1, tenant);
            statement.setString(2, company);
            statement.setString(3, calculation);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) allocations.add(new CalculationSnapshot.AllocationLine(
                        rows.getString(1), rows.getBigDecimal(2), rows.getString(3), rows.getString(4)));
            }
        }
        List<String> evidence = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT evidence_ref FROM syirkah_calculation_snapshot_evidence
                WHERE tenant_id = ? AND company_id = ? AND calculation_id = ?
                ORDER BY evidence_ordinal
                """)) {
            statement.setString(1, tenant);
            statement.setString(2, company);
            statement.setString(3, calculation);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) evidence.add(rows.getString(1));
            }
        }
        return new CalculationSnapshot(tenant, company, calculation, row.getString("agreement_id"),
                row.getInt("agreement_revision"), row.getString("source_close_id"),
                row.getDate("period_start").toLocalDate(), row.getDate("period_end").toLocalDate(),
                row.getTimestamp("source_cutoff_at").toInstant(), row.getString("algorithm_id"),
                row.getString("algorithm_version"), row.getString("sharia_policy_id"),
                row.getString("sharia_policy_version"), row.getString("currency_code"),
                row.getInt("currency_scale"), row.getBigDecimal("net_result"),
                CalculationSnapshot.ResultType.valueOf(row.getString("result_type")),
                CalculationSnapshot.LossClassification.valueOf(row.getString("loss_classification")),
                allocations, evidence, row.getString("content_hash"));
    }

    private static void bindSnapshot(PreparedStatement s, CalculationSnapshot x) throws SQLException {
        s.setString(1, x.tenantId()); s.setString(2, x.companyId()); s.setString(3, x.calculationId());
        s.setString(4, x.agreementId()); s.setInt(5, x.agreementRevision()); s.setString(6, x.sourceCloseId());
        s.setDate(7, Date.valueOf(x.periodStart())); s.setDate(8, Date.valueOf(x.periodEnd()));
        s.setTimestamp(9, Timestamp.from(x.sourceCutoffAt())); s.setString(10, x.algorithmId());
        s.setString(11, x.algorithmVersion()); s.setString(12, x.shariaPolicyId());
        s.setString(13, x.shariaPolicyVersion()); s.setString(14, x.currencyCode());
        s.setInt(15, x.currencyScale()); s.setBigDecimal(16, x.netResult());
        s.setString(17, x.resultType().name()); s.setString(18, x.lossClassification().name());
        s.setString(19, x.contentHash());
    }

    private static void insertAllocations(Connection c, CalculationSnapshot x) throws SQLException {
        try (PreparedStatement s = c.prepareStatement("""
                INSERT INTO syirkah_calculation_snapshot_allocation
                (tenant_id, company_id, calculation_id, party_id, amount, allocation_basis, allocation_ratio)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """)) {
            for (var line : x.allocations()) {
                s.setString(1, x.tenantId()); s.setString(2, x.companyId()); s.setString(3, x.calculationId());
                s.setString(4, line.partyId()); s.setBigDecimal(5, line.amount());
                s.setString(6, line.allocationBasis()); s.setString(7, line.allocationRatio()); s.addBatch();
            }
            if (!x.allocations().isEmpty()) s.executeBatch();
        }
    }

    private static void insertEvidence(Connection c, CalculationSnapshot x) throws SQLException {
        setScope(c, x.tenantId(), x.companyId());
        try (PreparedStatement s = c.prepareStatement("""
                INSERT INTO syirkah_calculation_snapshot_evidence
                (tenant_id, company_id, calculation_id, evidence_ordinal, evidence_ref)
                VALUES (?, ?, ?, ?, ?)
                """)) {
            for (int i = 0; i < x.evidenceRefs().size(); i++) {
                s.setString(1, x.tenantId()); s.setString(2, x.companyId()); s.setString(3, x.calculationId());
                s.setInt(4, i); s.setString(5, x.evidenceRefs().get(i)); s.addBatch();
            }
            if (!x.evidenceRefs().isEmpty()) s.executeBatch();
        }
    }

    private static SnapshotIdentity findIdentity(Connection c, String tenantId, String calculationId)
            throws SQLException {
        try (PreparedStatement s = c.prepareStatement("""
                SELECT company_id, content_hash FROM syirkah_calculation_snapshot
                WHERE tenant_id = ? AND calculation_id = ?
                """)) {
            s.setString(1, tenantId);
            s.setString(2, calculationId);
            try (ResultSet rows = s.executeQuery()) {
                return rows.next() ? new SnapshotIdentity(rows.getString(1), rows.getString(2)) : null;
            }
        }
    }

    private static void lock(Connection c, String tenantId, String calculationId) throws SQLException {
        String key = "calculation-snapshot|" + tenantId.length() + ":" + tenantId
                + "|" + calculationId.length() + ":" + calculationId;
        try (PreparedStatement s = c.prepareStatement("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))")) {
            s.setString(1, key); s.execute();
        }
    }

    private <T> T transaction(String tenant, String company, SqlWork<T> work) {
        try (Connection c = dataSource.getConnection()) {
            boolean auto = c.getAutoCommit();
            try {
                c.setAutoCommit(false);
                setScope(c, tenant, company == null ? "" : company);
                T value = work.run(c); c.commit(); return value;
            } catch (RuntimeException | SQLException | Error failure) {
                try { c.rollback(); } catch (SQLException rollback) { failure.addSuppressed(rollback); }
                if (failure instanceof RuntimeException runtime) throw runtime;
                if (failure instanceof Error error) throw error;
                throw new PersistenceException("Unable to persist or read calculation snapshot", failure);
            } finally {
                try { c.setAutoCommit(auto); } catch (SQLException ignored) { }
            }
        } catch (SQLException failure) {
            throw new PersistenceException("Unable to acquire calculation snapshot connection", failure);
        }
    }

    private static void setScope(Connection c, String tenant, String company) throws SQLException {
        try (PreparedStatement scope = c.prepareStatement(
                "SELECT set_config('app.tenant_id', ?, true), set_config('app.company_id', ?, true)")) {
            scope.setString(1, tenant);
            scope.setString(2, company);
            try (ResultSet rows = scope.executeQuery()) {
                if (!rows.next() || !tenant.equals(rows.getString(1)) || !company.equals(rows.getString(2))) {
                    throw new SQLException("unable to establish calculation snapshot tenant/company RLS scope");
                }
            }
        }
    }

    private static void require(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
    }
    @FunctionalInterface private interface SqlWork<T> { T run(Connection connection) throws SQLException; }
    private record SnapshotIdentity(String companyId, String contentHash) { }

    public static class PersistenceException extends RuntimeException {
        public PersistenceException(String message, Throwable cause) { super(message, cause); }
    }
    public static final class SnapshotIdentityConflictException extends PersistenceException {
        public SnapshotIdentityConflictException(String message) { super(message, null); }
    }
    public static final class SnapshotCorruptionException extends PersistenceException {
        public SnapshotCorruptionException(String message) { super(message, null); }
    }
}
