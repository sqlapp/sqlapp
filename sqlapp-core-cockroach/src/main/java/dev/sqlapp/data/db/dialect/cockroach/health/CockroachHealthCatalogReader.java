/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.cockroach.health;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import dev.sqlapp.data.db.health.CatalogRead;
import dev.sqlapp.data.db.health.ConstraintState;
import dev.sqlapp.data.db.health.HealthCatalogReader;
import dev.sqlapp.data.db.health.HealthCheckRules;
import dev.sqlapp.data.db.health.IndexState;
import dev.sqlapp.data.db.health.SequenceState;
import dev.sqlapp.data.db.metadata.SequenceNextValues;
import dev.sqlapp.data.diagnostics.DiagnosticTarget;

/**
 * Health check catalog reader for CockroachDB 24.3 and later.
 * <p>
 * Reads user sequences (including current position via
 * {@code pg_sequence_last_value}), index validity ({@code pg_index.indisvalid}),
 * and unvalidated CHECK/FOREIGN KEY constraints ({@code pg_constraint.convalidated}).
 * CockroachDB does not have transaction ID wraparound, PostgreSQL declarative
 * partitioned indexes, or {@code NOT ENFORCED} constraints.
 */
public class CockroachHealthCatalogReader implements HealthCatalogReader {

	private static final String USER_SCHEMAS = "n.nspname NOT IN ('pg_catalog', 'information_schema', 'crdb_internal', 'pg_extension') "
			+ "AND n.nspname NOT LIKE 'pg\\_toast%' AND n.nspname NOT LIKE 'pg\\_temp%'";

	static final String SEQUENCES = "SELECT c.oid AS sequence_oid, n.nspname AS sequence_schema, "
			+ "c.relname AS sequence_name, s.seqstart, s.seqmin, s.seqmax, s.seqincrement, s.seqcycle, "
			+ "pg_catalog.has_sequence_privilege(c.oid, 'SELECT,USAGE') AS readable, "
			+ "CASE WHEN pg_catalog.has_sequence_privilege(c.oid, 'SELECT,USAGE') "
			+ "THEN pg_catalog.pg_sequence_last_value(c.oid) END AS last_value "
			+ "FROM pg_catalog.pg_sequence s "
			+ "JOIN pg_catalog.pg_class c ON c.oid = s.seqrelid "
			+ "JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace "
			+ "WHERE " + USER_SCHEMAS
			+ " ORDER BY n.nspname, c.relname, c.oid";

	static final String INDEXES = "SELECT n.nspname AS table_schema, t.relname AS table_name, "
			+ "c.relname AS index_name, i.indisvalid "
			+ "FROM pg_catalog.pg_index i "
			+ "JOIN pg_catalog.pg_class c ON c.oid = i.indexrelid "
			+ "JOIN pg_catalog.pg_class t ON t.oid = i.indrelid "
			+ "JOIN pg_catalog.pg_namespace n ON n.oid = t.relnamespace "
			+ "WHERE t.relkind IN ('r', 'm') AND " + USER_SCHEMAS
			+ " ORDER BY n.nspname, t.relname, c.relname";

	static final String CONSTRAINTS = "SELECT n.nspname AS table_schema, t.relname AS table_name, "
			+ "c.conname, c.contype, c.convalidated "
			+ "FROM pg_catalog.pg_constraint c "
			+ "JOIN pg_catalog.pg_class t ON t.oid = c.conrelid "
			+ "JOIN pg_catalog.pg_namespace n ON n.oid = t.relnamespace "
			+ "WHERE c.contype IN ('c', 'f') AND " + USER_SCHEMAS
			+ " ORDER BY n.nspname, t.relname, c.conname";

	@Override
	public Set<String> supportedRules() {
		return Set.of(HealthCheckRules.SEQUENCE_USAGE_WARNING.id(), HealthCheckRules.SEQUENCE_USAGE_ERROR.id(),
				HealthCheckRules.INVALID_INDEX.id(), HealthCheckRules.CONSTRAINT_NOT_VALIDATED.id());
	}

	@Override
	public CatalogRead<SequenceState> readSequences(final Connection connection, final int timeoutSeconds)
			throws SQLException {
		final List<SequenceState> states = new ArrayList<>();
		try (Statement statement = connection.createStatement()) {
			statement.setQueryTimeout(timeoutSeconds);
			try (ResultSet rs = statement.executeQuery(SEQUENCES)) {
				while (rs.next()) {
					states.add(mapSequence(rs));
				}
			}
		}
		return new CatalogRead<>(states, List.of("pg_catalog.pg_sequence", "pg_catalog.pg_class"), null);
	}

	static SequenceState mapSequence(final ResultSet rs) throws SQLException {
		final DiagnosticTarget target = new DiagnosticTarget(null, rs.getString("sequence_schema"), "SEQUENCE", null,
				rs.getString("sequence_name"));
		final BigDecimal start = rs.getBigDecimal("seqstart");
		final BigDecimal min = rs.getBigDecimal("seqmin");
		final BigDecimal max = rs.getBigDecimal("seqmax");
		final BigDecimal increment = rs.getBigDecimal("seqincrement");
		final boolean cycle = rs.getBoolean("seqcycle");
		final boolean readable = rs.getBoolean("readable");
		if (!readable) {
			return new SequenceState(target, start, min, max, increment, cycle, null,
					"Missing SELECT or USAGE privilege on sequence.", List.of(), false);
		}
		final BigDecimal last = rs.getBigDecimal("last_value");
		final BigDecimal next = last == null ? start : SequenceNextValues.after(last, increment, min, max, cycle);
		return new SequenceState(target, start, min, max, increment, cycle, next, null, List.of(), false);
	}

	@Override
	public CatalogRead<IndexState> readIndexes(final Connection connection, final int timeoutSeconds)
			throws SQLException {
		final List<IndexState> states = new ArrayList<>();
		try (Statement statement = connection.createStatement()) {
			statement.setQueryTimeout(timeoutSeconds);
			try (ResultSet rs = statement.executeQuery(INDEXES)) {
				while (rs.next()) {
					final DiagnosticTarget target = new DiagnosticTarget(null, rs.getString("table_schema"), "INDEX",
							rs.getString("table_name"), rs.getString("index_name"));
					final boolean valid = rs.getBoolean("indisvalid");
					states.add(valid ? new IndexState(target, IndexState.Status.USABLE, null)
							: new IndexState(target, IndexState.Status.INVALID, "pg_index.indisvalid is false",
									"Drop and recreate the index, or verify whether an online schema change job failed."));
				}
			}
		}
		return new CatalogRead<>(states, List.of("pg_catalog.pg_index", "pg_catalog.pg_class"), null);
	}

	@Override
	public CatalogRead<ConstraintState> readConstraints(final Connection connection, final int timeoutSeconds)
			throws SQLException {
		final List<ConstraintState> states = new ArrayList<>();
		try (Statement statement = connection.createStatement()) {
			statement.setQueryTimeout(timeoutSeconds);
			try (ResultSet rs = statement.executeQuery(CONSTRAINTS)) {
				while (rs.next()) {
					final String schema = rs.getString("table_schema");
					final String table = rs.getString("table_name");
					final String name = rs.getString("conname");
					final String kind = "f".equals(rs.getString("contype")) ? "foreign key" : "check";
					final boolean validated = rs.getBoolean("convalidated");
					final DiagnosticTarget target = new DiagnosticTarget(null, schema, "CONSTRAINT", table, name);
					states.add(validated ? new ConstraintState(target, kind, ConstraintState.Status.VALID, null)
							: new ConstraintState(target, kind, ConstraintState.Status.NOT_VALIDATED,
									"Run ALTER TABLE ... VALIDATE CONSTRAINT to validate existing rows."));
				}
			}
		}
		return new CatalogRead<>(states, List.of("pg_catalog.pg_constraint", "pg_catalog.pg_class"), null);
	}
}
