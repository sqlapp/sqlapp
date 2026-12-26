/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.health;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import dev.sqlapp.data.db.health.CatalogRead;
import dev.sqlapp.data.db.health.ColumnRange;
import dev.sqlapp.data.db.health.ConstraintState;
import dev.sqlapp.data.db.health.HealthCatalogReader;
import dev.sqlapp.data.db.health.HealthCheckRules;
import dev.sqlapp.data.db.health.IndexState;
import dev.sqlapp.data.db.health.SequenceState;
import dev.sqlapp.data.db.metadata.SequenceNextValues;
import dev.sqlapp.data.diagnostics.DiagnosticTarget;

/**
 * Health check catalog of SQL Server 2016 and later and Azure SQL. The catalog
 * views leave out objects that the user may not see instead of failing, so a
 * user without {@code VIEW DEFINITION} on the database gets an incomplete
 * result.
 */
public class SqlServerHealthCatalogReader implements HealthCatalogReader {

	static final String HIDDEN_OBJECTS = "The user does not have VIEW DEFINITION on the database, "
			+ "so the catalog views can leave out objects without notice.";

	/**
	 * Whether every definition is visible, and whether
	 * {@code sys.sequences.last_used_value} (2017 and later) exists.
	 */
	static final String ENVIRONMENT = "SELECT HAS_PERMS_BY_NAME(NULL, 'DATABASE', 'VIEW DEFINITION'), "
			+ "(SELECT COUNT(*) FROM sys.all_columns WHERE object_id = OBJECT_ID('sys.sequences') "
			+ "AND name = 'last_used_value')";

	static final String IDENTITIES = "SELECT s.name AS table_schema, t.name AS table_name, c.name AS column_name, "
			+ "TYPE_NAME(c.system_type_id) AS base_type, c.precision, c.scale, "
			+ "CAST(c.seed_value AS decimal(38, 0)) AS seed_value, "
			+ "CAST(c.increment_value AS decimal(38, 0)) AS increment_value, "
			+ "CAST(c.last_value AS decimal(38, 0)) AS last_value FROM sys.identity_columns c "
			+ "JOIN sys.tables t ON t.object_id = c.object_id JOIN sys.schemas s ON s.schema_id = t.schema_id "
			+ "WHERE t.is_ms_shipped = 0 ORDER BY s.name, t.name";

	static final String INDEXES = "SELECT s.name AS table_schema, o.name AS table_name, i.name AS index_name, "
			+ "i.type, i.is_disabled, RTRIM(o.type) AS object_type FROM sys.indexes i "
			+ "JOIN sys.objects o ON o.object_id = i.object_id JOIN sys.schemas s ON s.schema_id = o.schema_id "
			+ "WHERE o.type IN ('U', 'V') AND o.is_ms_shipped = 0 AND i.index_id > 0 AND i.is_hypothetical = 0 "
			+ "ORDER BY s.name, o.name, i.index_id";

	/**
	 * A constraint with NOT FOR REPLICATION is never trusted, also after a
	 * validation, so this state is not reported for it.
	 */
	static final String CONSTRAINTS = "SELECT s.name AS table_schema, t.name AS table_name, c.name AS constraint_name, "
			+ "c.kind, c.is_disabled, CASE WHEN c.is_not_for_replication = 1 THEN 0 ELSE c.is_not_trusted END "
			+ "AS not_validated FROM (SELECT f.name, f.parent_object_id, f.is_ms_shipped, f.is_disabled, "
			+ "f.is_not_trusted, f.is_not_for_replication, 'foreign key' AS kind FROM sys.foreign_keys f "
			+ "UNION ALL SELECT k.name, k.parent_object_id, k.is_ms_shipped, k.is_disabled, k.is_not_trusted, "
			+ "k.is_not_for_replication, 'check' FROM sys.check_constraints k) c "
			+ "JOIN sys.tables t ON t.object_id = c.parent_object_id JOIN sys.schemas s ON s.schema_id = t.schema_id "
			+ "WHERE t.is_ms_shipped = 0 AND c.is_ms_shipped = 0 ORDER BY s.name, t.name, c.name";

	private record Environment(boolean complete, boolean lastUsedValue) {
	}

	static final String AMBIGUOUS_DEFAULT = "A column default names this sequence without a schema, and several "
			+ "schemas have a sequence of this name, so the filled column is not known. "
			+ "Name the schema in the default.";

	/**
	 * One row for each sequence and column whose default refers to it.
	 * <p>
	 * {@code sys.sql_expression_dependencies} would name the sequence exactly, but
	 * only {@code db_owner} may select from it by default. The server stores a
	 * default in a normalized form, {@code NEXT VALUE FOR [schema].[name]}, and
	 * without a schema only if it was written so. That form is compared instead.
	 * </p>
	 */
	static String sequenceSql(final boolean lastUsedValue) {
		return "SELECT q.object_id AS sequence_id, qs.name AS sequence_schema, q.name AS sequence_name, "
				+ "CAST(q.start_value AS decimal(38, 0)) AS start_value, "
				+ "CAST(q.minimum_value AS decimal(38, 0)) AS minimum_value, "
				+ "CAST(q.maximum_value AS decimal(38, 0)) AS maximum_value, "
				+ "CAST(q.increment AS decimal(38, 0)) AS increment_value, q.is_cycling, "
				+ "CAST(q.current_value AS decimal(38, 0)) AS current_value, "
				+ (lastUsedValue
						? "CASE WHEN q.last_used_value IS NULL AND q.current_value = q.start_value THEN 1 ELSE 0 END"
						: "0")
				+ " AS unused, CASE WHEN q.same_name > 1 AND EXISTS (SELECT 1 FROM sys.default_constraints x WHERE "
				+ unqualified("x") + ") THEN 1 ELSE 0 END AS ambiguous, ts.name AS table_schema, t.name AS table_name, c.name AS column_name, "
				+ "TYPE_NAME(c.system_type_id) AS base_type, c.precision, c.scale "
				+ "FROM (SELECT z.*, COUNT(*) OVER (PARTITION BY z.name) AS same_name FROM sys.sequences z) q "
				+ "JOIN sys.schemas qs ON qs.schema_id = q.schema_id "
				+ "LEFT JOIN sys.default_constraints u ON CHARINDEX(N'NEXT VALUE FOR ' + QUOTENAME(qs.name) + N'.' "
				+ "+ QUOTENAME(q.name), u.definition) > 0 OR (q.same_name = 1 AND " + unqualified("u") + ") "
				+ "LEFT JOIN sys.tables t ON t.object_id = u.parent_object_id "
				+ "LEFT JOIN sys.schemas ts ON ts.schema_id = t.schema_id "
				+ "LEFT JOIN sys.columns c ON c.object_id = t.object_id AND c.column_id = u.parent_column_id "
				+ "WHERE q.is_ms_shipped = 0 ORDER BY qs.name, q.name, q.object_id, ts.name, t.name, c.column_id";
	}

	/** The default names the sequence {@code q} without a schema. */
	private static String unqualified(final String constraint) {
		final String reference = "CHARINDEX(N'NEXT VALUE FOR ' + QUOTENAME(q.name)";
		return "(" + reference + ", " + constraint + ".definition) > 0 AND " + reference + " + N'.', " + constraint
				+ ".definition) = 0)";
	}

	@Override
	public Set<String> supportedRules() {
		return Set.of(HealthCheckRules.SEQUENCE_USAGE_WARNING.id(), HealthCheckRules.SEQUENCE_USAGE_ERROR.id(),
				HealthCheckRules.DISABLED_INDEX.id(), HealthCheckRules.CONSTRAINT_NOT_VALIDATED.id(),
				HealthCheckRules.CONSTRAINT_NOT_ENFORCED.id());
	}

	private static Environment environment(final Connection connection, final int timeoutSeconds)
			throws SQLException {
		try (Statement statement = connection.createStatement()) {
			statement.setQueryTimeout(timeoutSeconds);
			try (ResultSet rs = statement.executeQuery(ENVIRONMENT)) {
				rs.next();
				return new Environment(rs.getInt(1) == 1, rs.getInt(2) > 0);
			}
		}
	}

	@Override
	public CatalogRead<SequenceState> readSequences(final Connection connection, final int timeoutSeconds)
			throws SQLException {
		final Environment environment = environment(connection, timeoutSeconds);
		final List<SequenceState> states = new ArrayList<>();
		try (Statement statement = connection.createStatement()) {
			statement.setQueryTimeout(timeoutSeconds);
			try (ResultSet rs = statement.executeQuery(sequenceSql(environment.lastUsedValue()))) {
				long current = Long.MIN_VALUE;
				SequenceState state = null;
				List<ColumnRange> columns = new ArrayList<>();
				while (rs.next()) {
					final long id = rs.getLong("sequence_id");
					if (state == null || id != current) {
						add(states, state, columns);
						current = id;
						state = sequence(rs);
						columns = new ArrayList<>();
					}
					if (rs.getString("column_name") != null) {
						columns.add(column(rs));
					}
				}
				add(states, state, columns);
			}
			try (ResultSet rs = statement.executeQuery(IDENTITIES)) {
				while (rs.next()) {
					states.add(identity(column(rs), rs.getBigDecimal("seed_value"),
							rs.getBigDecimal("increment_value"), rs.getBigDecimal("last_value")));
				}
			}
		}
		return new CatalogRead<>(states, List.of("sys.sequences", "sys.identity_columns",
				"sys.default_constraints", "sys.columns"),
				environment.complete() ? null : HIDDEN_OBJECTS);
	}

	private static void add(final List<SequenceState> states, final SequenceState state,
			final List<ColumnRange> columns) {
		if (state != null) {
			states.add(new SequenceState(state.target(), state.start(), state.min(), state.max(), state.increment(),
					state.cycle(), state.next(), state.unreadReason(), columns, false));
		}
	}

	private static SequenceState sequence(final ResultSet rs) throws SQLException {
		final BigDecimal min = rs.getBigDecimal("minimum_value");
		final BigDecimal max = rs.getBigDecimal("maximum_value");
		final BigDecimal increment = rs.getBigDecimal("increment_value");
		final boolean cycle = rs.getBoolean("is_cycling");
		final BigDecimal current = rs.getBigDecimal("current_value");
		// current_value is the start value both for an unused sequence and after its
		// first value. Before 2017 the two cannot be told apart; one value is then
		// counted as used.
		final BigDecimal next = rs.getInt("unused") == 1 ? current
				: SequenceNextValues.after(current, increment, min, max, cycle);
		final boolean ambiguous = rs.getInt("ambiguous") == 1;
		return new SequenceState(new DiagnosticTarget(null, rs.getString("sequence_schema"), "SEQUENCE", null,
				rs.getString("sequence_name")), rs.getBigDecimal("start_value"), min, max, increment, cycle,
				ambiguous ? null : next, ambiguous ? AMBIGUOUS_DEFAULT : null, List.of(), false);
	}

	/** An identity column: its type is its range, and it never cycles. */
	static SequenceState identity(final ColumnRange column, final BigDecimal seed, final BigDecimal increment,
			final BigDecimal last) {
		final BigDecimal next = last == null ? seed : last.add(increment);
		return new SequenceState(
				new DiagnosticTarget(null, column.schema(), "COLUMN", column.table(), column.column()), seed,
				column.min(), column.max(), increment, false, next, null, List.of(), true);
	}

	private static ColumnRange column(final ResultSet rs) throws SQLException {
		return column(rs.getString("table_schema"), rs.getString("table_name"), rs.getString("column_name"),
				rs.getString("base_type"), rs.getInt("precision"), rs.getInt("scale"));
	}

	static ColumnRange column(final String schema, final String table, final String column, final String baseType,
			final int precision, final int scale) {
		return switch (baseType) {
		case "tinyint" -> new ColumnRange(schema, table, column, baseType, BigDecimal.ZERO, BigDecimal.valueOf(255));
		case "smallint" -> ColumnRange.signed(schema, table, column, baseType, 16);
		case "int" -> ColumnRange.signed(schema, table, column, baseType, 32);
		case "bigint" -> ColumnRange.signed(schema, table, column, baseType, 64);
		case "decimal", "numeric" -> ColumnRange.digits(schema, table, column,
				baseType + "(" + precision + "," + scale + ")", precision - scale);
		default -> ColumnRange.unlimited(schema, table, column, baseType);
		};
	}

	@Override
	public CatalogRead<IndexState> readIndexes(final Connection connection, final int timeoutSeconds)
			throws SQLException {
		final Environment environment = environment(connection, timeoutSeconds);
		final List<IndexState> states = new ArrayList<>();
		try (Statement statement = connection.createStatement()) {
			statement.setQueryTimeout(timeoutSeconds);
			try (ResultSet rs = statement.executeQuery(INDEXES)) {
				while (rs.next()) {
					final boolean disabled = rs.getBoolean("is_disabled");
					final int type = rs.getInt("type");
					final boolean table = "U".equals(rs.getString("object_type"));
					// 1 is a clustered index, 5 a clustered columnstore index.
					final String detail = disabled && table && (type == 1 || type == 5)
							? "It is the clustered index, so the data of the table cannot be read or changed."
							: null;
					states.add(new IndexState(
							new DiagnosticTarget(null, rs.getString("table_schema"), "INDEX",
									rs.getString("table_name"), rs.getString("index_name")),
							disabled ? IndexState.Status.DISABLED : IndexState.Status.USABLE, detail));
				}
			}
		}
		return new CatalogRead<>(states, List.of("sys.indexes", "sys.objects"),
				environment.complete() ? null : HIDDEN_OBJECTS);
	}

	@Override
	public CatalogRead<ConstraintState> readConstraints(final Connection connection, final int timeoutSeconds)
			throws SQLException {
		final Environment environment = environment(connection, timeoutSeconds);
		final List<ConstraintState> states = new ArrayList<>();
		try (Statement statement = connection.createStatement()) {
			statement.setQueryTimeout(timeoutSeconds);
			try (ResultSet rs = statement.executeQuery(CONSTRAINTS)) {
				while (rs.next()) {
					final ConstraintState.Status status;
					String action = null;
					if (rs.getBoolean("is_disabled")) {
						status = ConstraintState.Status.NOT_ENFORCED;
						action = "Check that this is intended; otherwise enable it with ALTER TABLE ... WITH CHECK CHECK "
								+ "CONSTRAINT.";
					} else if (rs.getBoolean("not_validated")) {
						status = ConstraintState.Status.NOT_VALIDATED;
						action = "Correct the rows that violate it, then run ALTER TABLE ... WITH CHECK CHECK CONSTRAINT.";
					} else {
						status = ConstraintState.Status.VALID;
					}
					states.add(new ConstraintState(
							new DiagnosticTarget(null, rs.getString("table_schema"), "CONSTRAINT",
									rs.getString("table_name"), rs.getString("constraint_name")),
							rs.getString("kind"), status, action));
				}
			}
		}
		return new CatalogRead<>(states, List.of("sys.foreign_keys", "sys.check_constraints", "sys.tables"),
				environment.complete() ? null : HIDDEN_OBJECTS);
	}
}
