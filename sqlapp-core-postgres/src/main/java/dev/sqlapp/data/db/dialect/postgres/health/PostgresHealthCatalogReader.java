/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.health;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import dev.sqlapp.data.db.health.CatalogRead;
import dev.sqlapp.data.db.health.ColumnRange;
import dev.sqlapp.data.db.health.HealthCatalogReader;
import dev.sqlapp.data.db.health.HealthCheckRules;
import dev.sqlapp.data.db.health.IndexState;
import dev.sqlapp.data.db.health.SequenceState;
import dev.sqlapp.data.db.metadata.SequenceNextValues;
import dev.sqlapp.data.diagnostics.DiagnosticTarget;

/**
 * Health check catalog of PostgreSQL 10 and later. The catalogs are readable by
 * every user, so no object is hidden; only the last value of a sequence needs a
 * privilege. {@code pg_stat_progress_create_index} is used from 12.
 */
public class PostgresHealthCatalogReader implements HealthCatalogReader {

	private static final String USER_SCHEMAS = "n.nspname NOT IN ('pg_catalog', 'information_schema') "
			+ "AND n.nspname NOT LIKE 'pg\\_toast%' AND n.nspname NOT LIKE 'pg\\_temp%'";

	/**
	 * One row for each sequence and column that it fills: the owning column
	 * (deptype a or i), and columns whose default refers to the sequence. The
	 * privilege is read together with the value, because the value is NULL for an
	 * unused sequence as well as for a missing privilege. Domains are resolved to
	 * their base type.
	 */
	static final String SEQUENCES = "SELECT c.oid AS sequence_oid, n.nspname AS sequence_schema, "
			+ "c.relname AS sequence_name, s.seqstart, s.seqmin, s.seqmax, s.seqincrement, s.seqcycle, "
			+ "pg_catalog.has_sequence_privilege(c.oid, 'SELECT,USAGE') AS readable, "
			+ "(c.relpersistence = 'u' AND pg_catalog.pg_is_in_recovery()) AS unlogged_on_standby, "
			+ "CASE WHEN pg_catalog.has_sequence_privilege(c.oid, 'SELECT,USAGE') "
			+ "AND NOT (c.relpersistence = 'u' AND pg_catalog.pg_is_in_recovery()) "
			+ "THEN pg_catalog.pg_sequence_last_value(c.oid) END AS last_value, "
			+ "tn.nspname AS table_schema, t.relname AS table_name, a.attname AS column_name, "
			+ "pg_catalog.format_type(a.atttypid, a.atttypmod) AS type_name, "
			+ "CASE WHEN ty.typtype = 'd' THEN pg_catalog.format_type(ty.typbasetype, NULL) "
			+ "ELSE pg_catalog.format_type(a.atttypid, NULL) END AS base_type, "
			+ "CASE WHEN ty.typtype = 'd' THEN ty.typtypmod ELSE a.atttypmod END AS type_modifier "
			+ "FROM pg_catalog.pg_sequence s JOIN pg_catalog.pg_class c ON c.oid = s.seqrelid "
			+ "JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace "
			+ "LEFT JOIN (SELECT d.objid AS seqrelid, d.refobjid AS attrelid, d.refobjsubid AS attnum "
			+ "FROM pg_catalog.pg_depend d WHERE d.classid = 'pg_catalog.pg_class'::regclass "
			+ "AND d.refclassid = 'pg_catalog.pg_class'::regclass AND d.refobjsubid > 0 AND d.deptype IN ('a', 'i') "
			+ "UNION SELECT d.refobjid, ad.adrelid, ad.adnum FROM pg_catalog.pg_depend d "
			+ "JOIN pg_catalog.pg_attrdef ad ON ad.oid = d.objid "
			+ "WHERE d.classid = 'pg_catalog.pg_attrdef'::regclass AND d.refclassid = 'pg_catalog.pg_class'::regclass"
			+ ") u ON u.seqrelid = c.oid "
			+ "LEFT JOIN pg_catalog.pg_attribute a ON a.attrelid = u.attrelid AND a.attnum = u.attnum "
			+ "AND NOT a.attisdropped LEFT JOIN pg_catalog.pg_type ty ON ty.oid = a.atttypid "
			+ "LEFT JOIN pg_catalog.pg_class t ON t.oid = a.attrelid "
			+ "LEFT JOIN pg_catalog.pg_namespace tn ON tn.oid = t.relnamespace "
			+ "WHERE c.relpersistence <> 't' AND " + USER_SCHEMAS
			+ " ORDER BY n.nspname, c.relname, c.oid, tn.nspname, t.relname, a.attnum";

	@Override
	public Set<String> supportedRules() {
		return Set.of(HealthCheckRules.SEQUENCE_USAGE_WARNING.id(), HealthCheckRules.SEQUENCE_USAGE_ERROR.id(),
				HealthCheckRules.INVALID_INDEX.id(), HealthCheckRules.INCOMPLETE_PARTITIONED_INDEX.id());
	}

	// -------------------------------------------------------------- sequences

	@Override
	public CatalogRead<SequenceState> readSequences(final Connection connection, final int timeoutSeconds)
			throws SQLException {
		final List<SequenceState> states = new ArrayList<>();
		try (Statement statement = connection.createStatement()) {
			statement.setQueryTimeout(timeoutSeconds);
			try (ResultSet rs = statement.executeQuery(SEQUENCES)) {
				long current = -1;
				SequenceState state = null;
				List<ColumnRange> columns = new ArrayList<>();
				while (rs.next()) {
					final long oid = rs.getLong("sequence_oid");
					if (oid != current) {
						add(states, state, columns);
						current = oid;
						state = sequence(rs);
						columns = new ArrayList<>();
					}
					if (rs.getString("column_name") != null) {
						columns.add(column(rs));
					}
				}
				add(states, state, columns);
			}
		}
		return new CatalogRead<>(states,
				List.of("pg_sequence", "pg_class", "pg_depend", "pg_attrdef", "pg_attribute", "pg_type"), null);
	}

	private static void add(final List<SequenceState> states, final SequenceState state,
			final List<ColumnRange> columns) {
		if (state != null) {
			states.add(new SequenceState(state.target(), state.start(), state.min(), state.max(), state.increment(),
					state.cycle(), state.next(), state.unreadReason(), columns, false));
		}
	}

	private static SequenceState sequence(final ResultSet rs) throws SQLException {
		final DiagnosticTarget target = new DiagnosticTarget(null, rs.getString("sequence_schema"), "SEQUENCE", null,
				rs.getString("sequence_name"));
		final BigDecimal start = rs.getBigDecimal("seqstart");
		final BigDecimal min = rs.getBigDecimal("seqmin");
		final BigDecimal max = rs.getBigDecimal("seqmax");
		final BigDecimal increment = rs.getBigDecimal("seqincrement");
		final boolean cycle = rs.getBoolean("seqcycle");
		BigDecimal next = null;
		String unread = null;
		if (!rs.getBoolean("readable")) {
			unread = "The last value cannot be read without the SELECT or USAGE privilege on the sequence.";
		} else if (rs.getBoolean("unlogged_on_standby")) {
			unread = "The last value of an unlogged sequence cannot be read on a standby; check the primary.";
		} else {
			next = SequenceNextValues.after(rs.getBigDecimal("last_value"), increment, min, max, cycle);
			if (next == null) {
				next = start;
			}
		}
		return new SequenceState(target, start, min, max, increment, cycle, next, unread, List.of(), false);
	}

	private static ColumnRange column(final ResultSet rs) throws SQLException {
		return column(rs.getString("table_schema"), rs.getString("table_name"), rs.getString("column_name"),
				rs.getString("type_name"), rs.getString("base_type"), rs.getInt("type_modifier"));
	}

	static ColumnRange column(final String schema, final String table, final String column, final String typeName,
			final String baseType, final int modifier) {
		return switch (baseType) {
		case "smallint" -> ColumnRange.signed(schema, table, column, typeName, 16);
		case "integer" -> ColumnRange.signed(schema, table, column, typeName, 32);
		case "bigint" -> ColumnRange.signed(schema, table, column, typeName, 64);
		case "numeric" -> {
			if (modifier < 4) {
				yield ColumnRange.unlimited(schema, table, column, typeName);
			}
			// numeric(p, s) is stored as ((p << 16) | s) + 4; from 15 the scale has 11
			// bits and a sign.
			final int precision = ((modifier - 4) >> 16) & 0xFFFF;
			final int scale = (((modifier - 4) & 0x7FF) ^ 1024) - 1024;
			yield ColumnRange.digits(schema, table, column, typeName, precision - scale);
		}
		default -> ColumnRange.unlimited(schema, table, column, typeName);
		};
	}

	// ---------------------------------------------------------------- indexes

	/** The index statement; the progress view exists from PostgreSQL 12. */
	static String indexSql(final int majorVersion) {
		final boolean progress = majorVersion >= 12;
		return "SELECT i.indexrelid, n.nspname AS table_schema, t.relname AS table_name, c.relname AS index_name, "
				+ "c.relkind::text AS relkind, i.indisvalid, i.indislive, l.relation IS NOT NULL AS locked, "
				+ (progress ? "p.index_relid IS NOT NULL" : "false") + " AS building FROM pg_catalog.pg_index i "
				+ "JOIN pg_catalog.pg_class c ON c.oid = i.indexrelid "
				+ "JOIN pg_catalog.pg_class t ON t.oid = i.indrelid "
				+ "JOIN pg_catalog.pg_namespace n ON n.oid = t.relnamespace "
				+ "LEFT JOIN (SELECT DISTINCT k.relation FROM pg_catalog.pg_locks k WHERE k.locktype = 'relation' "
				+ "AND k.granted AND k.pid <> pg_catalog.pg_backend_pid() AND k.database = "
				+ "(SELECT db.oid FROM pg_catalog.pg_database db WHERE db.datname = pg_catalog.current_database()) "
				+ "AND k.mode IN ('ShareUpdateExclusiveLock', 'ShareLock', 'ShareRowExclusiveLock', 'ExclusiveLock', "
				+ "'AccessExclusiveLock')) l ON l.relation = t.oid AND NOT i.indisvalid "
				+ (progress
						? "LEFT JOIN (SELECT DISTINCT b.index_relid FROM pg_catalog.pg_stat_progress_create_index b "
								+ "WHERE b.datname = pg_catalog.current_database()) p ON p.index_relid = i.indexrelid "
						: "")
				+ "WHERE c.relpersistence <> 't' AND " + USER_SCHEMAS + " ORDER BY n.nspname, t.relname, c.relname";
	}

	@Override
	public CatalogRead<IndexState> readIndexes(final Connection connection, final int timeoutSeconds)
			throws SQLException {
		final int major = connection.getMetaData().getDatabaseMajorVersion();
		final Set<Long> invalid = new HashSet<>();
		List<IndexState> states = readIndexes(connection, timeoutSeconds, major, invalid, null);
		if (!invalid.isEmpty()) {
			// Rows and locks are not read at one instant: a build that ended in between
			// looks failed. Only an index that is invalid twice is reported.
			states = readIndexes(connection, timeoutSeconds, major, new HashSet<>(), invalid);
		}
		final List<String> sources = new ArrayList<>(List.of("pg_index", "pg_class", "pg_locks"));
		if (major >= 12) {
			sources.add("pg_stat_progress_create_index");
		}
		return new CatalogRead<>(states, sources, null);
	}

	/**
	 * @param found     filled with the indexes that look like a failed operation
	 * @param confirmed indexes that looked so before, or {@code null} for the first
	 *                  read; any other one is undecided
	 */
	private static List<IndexState> readIndexes(final Connection connection, final int timeoutSeconds,
			final int majorVersion, final Set<Long> found, final Set<Long> confirmed) throws SQLException {
		final List<IndexState> states = new ArrayList<>();
		try (Statement statement = connection.createStatement()) {
			statement.setQueryTimeout(timeoutSeconds);
			try (ResultSet rs = statement.executeQuery(indexSql(majorVersion))) {
				while (rs.next()) {
					final long oid = rs.getLong("indexrelid");
					IndexState.Status status = status(rs.getBoolean("indisvalid"), rs.getString("relkind"),
							rs.getBoolean("building"), rs.getBoolean("locked"));
					String detail = null;
					if (status == IndexState.Status.INVALID) {
						found.add(oid);
						if (confirmed != null && !confirmed.contains(oid)) {
							status = IndexState.Status.UNDECIDED;
						} else if (!rs.getBoolean("indislive")) {
							detail = "It is the remainder of DROP INDEX CONCURRENTLY.";
						}
					}
					if (status == IndexState.Status.UNDECIDED) {
						detail = "Another session locks the table or changed the index during the check; check again later.";
					}
					states.add(new IndexState(new DiagnosticTarget(null, rs.getString("table_schema"), "INDEX",
							rs.getString("table_name"), rs.getString("index_name")), status, detail));
				}
			}
		}
		return states;
	}

	static IndexState.Status status(final boolean valid, final String relkind, final boolean building,
			final boolean locked) {
		if (valid || building) {
			return IndexState.Status.USABLE;
		}
		if ("I".equals(relkind)) {
			return IndexState.Status.INCOMPLETE_PARTITIONED;
		}
		return locked ? IndexState.Status.UNDECIDED : IndexState.Status.INVALID;
	}
}
