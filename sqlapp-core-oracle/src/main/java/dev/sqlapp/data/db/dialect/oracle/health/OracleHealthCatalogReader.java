/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oracle.health;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.sqlapp.data.db.health.CatalogRead;
import dev.sqlapp.data.db.health.ColumnRange;
import dev.sqlapp.data.db.health.ConstraintState;
import dev.sqlapp.data.db.health.HealthCatalogReader;
import dev.sqlapp.data.db.health.HealthCheckRules;
import dev.sqlapp.data.db.health.IndexState;
import dev.sqlapp.data.db.health.SequenceState;
import dev.sqlapp.data.diagnostics.DiagnosticTarget;

/**
 * Health check catalog of Oracle Database 12c and later. It reads the
 * {@code DBA_} views, or the {@code ALL_} views when the user may not read them;
 * those leave out what the user cannot access, but have every object of the user.
 */
public class OracleHealthCatalogReader implements HealthCatalogReader {

	/** The user cannot see the object, or may not read it. */
	private static final Set<Integer> PERMISSION_ERRORS = Set.of(942, 1031, 41900);

	private static final int FETCH_SIZE = 1000;

	/** Digits that a scalable sequence puts before its value: instance and session. */
	private static final int SCALE_DIGITS = 6;

	private static final int MAX_LISTED = 3;

	/** Name of a sequence that belongs to an identity column. */
	private static final String IDENTITY_PREFIX = "ISEQ$$_";

	private static final String NAME = "(\"[^\"]+\"|[\\p{L}][\\p{L}\\p{N}_$#]*)";

	private static final Pattern NEXTVAL = Pattern
			.compile("(?:" + NAME + "\\s*\\.\\s*)?" + NAME + "\\s*\\.\\s*(?:\"NEXTVAL\"|(?i:nextval)\\b)");

	private record Views(String prefix, String user) {
		private String incompleteReason() {
			return "DBA_".equals(prefix) ? null
					: "The user cannot read the DBA_ views, so only objects that the user can access are visible. "
							+ "Grant SELECT_CATALOG_ROLE, or set schemas to the schema of the user, " + user + ".";
		}

		private <T> CatalogRead<T> read(final List<T> states, final String... names) {
			final List<String> sources = new ArrayList<>();
			for (final String name : names) {
				sources.add(prefix + name);
			}
			return new CatalogRead<>(states, sources, incompleteReason(), Set.of(user));
		}
	}

	private static Statement statement(final Connection connection, final int timeoutSeconds) throws SQLException {
		final Statement statement = connection.createStatement();
		statement.setQueryTimeout(timeoutSeconds);
		statement.setFetchSize(FETCH_SIZE);
		return statement;
	}

	private static Views views(final Statement statement) throws SQLException {
		final String user;
		try (ResultSet rs = statement.executeQuery("SELECT USER FROM DUAL")) {
			rs.next();
			user = rs.getString(1);
		}
		try (ResultSet rs = statement.executeQuery("SELECT 1 FROM DBA_OBJECTS WHERE 1 = 0")) {
			return new Views("DBA_", user);
		} catch (final SQLException e) {
			if (!PERMISSION_ERRORS.contains(e.getErrorCode())) {
				throw e;
			}
			return new Views("ALL_", user);
		}
	}

	private static String userSchemas(final String column) {
		return column + " IN (SELECT USERNAME FROM ALL_USERS WHERE ORACLE_MAINTAINED = 'N')";
	}

	@Override
	public Set<String> supportedRules() {
		return Set.of(HealthCheckRules.SEQUENCE_USAGE_WARNING.id(), HealthCheckRules.SEQUENCE_USAGE_ERROR.id(),
				HealthCheckRules.INVALID_INDEX.id(), HealthCheckRules.CONSTRAINT_NOT_VALIDATED.id(),
				HealthCheckRules.CONSTRAINT_NOT_ENFORCED.id());
	}

	// ------------------------------------------------------------- sequences

	/** Scalable and session sequences exist from 18c. */
	static String sequenceSql(final String views, final int majorVersion) {
		return "SELECT SEQUENCE_OWNER, SEQUENCE_NAME, MIN_VALUE, MAX_VALUE, INCREMENT_BY, CYCLE_FLAG, LAST_NUMBER, "
				+ (majorVersion >= 18 ? "SCALE_FLAG, EXTEND_FLAG" : "'N' AS SCALE_FLAG, 'N' AS EXTEND_FLAG") + " FROM "
				+ views + "SEQUENCES WHERE " + userSchemas("SEQUENCE_OWNER")
				// Every session starts such a sequence again.
				+ (majorVersion >= 18 ? " AND SESSION_FLAG = 'N'" : "")
				+ " ORDER BY SEQUENCE_OWNER, SEQUENCE_NAME";
	}

	@Override
	public CatalogRead<SequenceState> readSequences(final Connection connection, final int timeoutSeconds)
			throws SQLException {
		final int major = connection.getMetaData().getDatabaseMajorVersion();
		try (Statement statement = statement(connection, timeoutSeconds)) {
			final Views views = views(statement);
			final Map<List<String>, List<String>> identities = new HashMap<>();
			try (ResultSet rs = statement.executeQuery("SELECT OWNER, SEQUENCE_NAME, TABLE_NAME, COLUMN_NAME FROM "
					+ views.prefix + "TAB_IDENTITY_COLS WHERE TABLE_NAME NOT LIKE 'BIN$%' AND "
					+ userSchemas("OWNER"))) {
				while (rs.next()) {
					identities.put(List.of(rs.getString(1), rs.getString(2)),
							List.of(rs.getString(3), rs.getString(4)));
				}
			}
			final Map<List<String>, List<ColumnRange>> columns = columns(statement, views);
			final List<SequenceState> states = new ArrayList<>();
			try (ResultSet rs = statement.executeQuery(sequenceSql(views.prefix, major))) {
				while (rs.next()) {
					final List<String> id = List.of(rs.getString("SEQUENCE_OWNER"), rs.getString("SEQUENCE_NAME"));
					final List<String> identity = identities.get(id);
					// Without a column its table is in the recycle bin.
					if (identity != null || !id.get(1).startsWith(IDENTITY_PREFIX)) {
						states.add(sequence(rs, identity == null
								? new DiagnosticTarget(null, id.get(0), "SEQUENCE", null, id.get(1))
								: new DiagnosticTarget(null, id.get(0), "COLUMN", identity.get(0), identity.get(1)),
								columns.getOrDefault(id, List.of())));
					}
				}
			}
			return views.read(states, "SEQUENCES", "TAB_IDENTITY_COLS", "TAB_COLUMNS");
		}
	}

	/**
	 * Columns by the sequence that their default refers to. The default is a
	 * {@code LONG}, which SQL cannot search.
	 */
	private static Map<List<String>, List<ColumnRange>> columns(final Statement statement, final Views views)
			throws SQLException {
		final Map<List<String>, List<ColumnRange>> columns = new HashMap<>();
		try (ResultSet rs = statement.executeQuery("SELECT OWNER, TABLE_NAME, COLUMN_NAME, DATA_TYPE, DATA_PRECISION, "
				+ "DATA_SCALE, DATA_DEFAULT FROM " + views.prefix + "TAB_COLUMNS WHERE DEFAULT_LENGTH IS NOT NULL "
				+ "AND TABLE_NAME NOT LIKE 'BIN$%' AND " + userSchemas("OWNER")
				+ " ORDER BY OWNER, TABLE_NAME, COLUMN_ID")) {
			while (rs.next()) {
				// A LONG is a stream, so the columns are read in their order.
				final String owner = rs.getString(1);
				final String table = rs.getString(2);
				final String name = rs.getString(3);
				final String type = rs.getString(4);
				final BigDecimal precision = rs.getBigDecimal(5);
				final BigDecimal scale = rs.getBigDecimal(6);
				final String expression = rs.getString(7);
				for (final List<String> sequence : sequences(expression, owner)) {
					columns.computeIfAbsent(sequence, key -> new ArrayList<>())
							.add(column(owner, table, name, type, precision, scale));
				}
			}
		}
		return columns;
	}

	/** Owner and name of the sequences that a default takes a value from. */
	static Set<List<String>> sequences(final String expression, final String owner) {
		final Set<List<String>> sequences = new java.util.LinkedHashSet<>();
		if (expression != null) {
			final Matcher matcher = NEXTVAL.matcher(expression);
			while (matcher.find()) {
				sequences.add(List.of(matcher.group(1) == null ? owner : name(matcher.group(1)),
						name(matcher.group(2))));
			}
		}
		return sequences;
	}

	private static String name(final String text) {
		return text.startsWith("\"") ? text.substring(1, text.length() - 1) : text.toUpperCase(Locale.ROOT);
	}

	static ColumnRange column(final String owner, final String table, final String column, final String type,
			final BigDecimal precision, final BigDecimal scale) {
		if (!"NUMBER".equals(type) || precision == null) {
			return ColumnRange.unlimited(owner, table, column, type);
		}
		final int digits = scale == null ? 0 : scale.intValue();
		return ColumnRange.digits(owner, table, column,
				"NUMBER(" + precision + (digits == 0 ? "" : "," + digits) + ")", precision.intValue() - digits);
	}

	/** {@code LAST_NUMBER} is the next value, or with a cache the first value after it. */
	private static SequenceState sequence(final ResultSet rs, final DiagnosticTarget target,
			final List<ColumnRange> columns) throws SQLException {
		return sequence(target, rs.getBigDecimal("MIN_VALUE"), rs.getBigDecimal("MAX_VALUE"),
				rs.getBigDecimal("INCREMENT_BY"), "Y".equals(rs.getString("CYCLE_FLAG")),
				rs.getBigDecimal("LAST_NUMBER"), "Y".equals(rs.getString("SCALE_FLAG")),
				"Y".equals(rs.getString("EXTEND_FLAG")), columns);
	}

	static SequenceState sequence(final DiagnosticTarget target, final BigDecimal min, final BigDecimal max,
			final BigDecimal increment, final boolean cycle, final BigDecimal next, final boolean scale,
			final boolean extend, final List<ColumnRange> columns) {
		BigDecimal limit = max;
		List<ColumnRange> ranges = columns;
		if (scale) {
			if (!extend) {
				// The prefix takes its digits from those of the maximum.
				final int digits = max.precision() - max.scale() - SCALE_DIGITS;
				limit = BigDecimal.TEN.pow(Math.max(0, digits)).subtract(BigDecimal.ONE).min(max);
			}
			// Every value has the same length, so a column holds all of them or none.
			ranges = columns.stream().map(column -> ColumnRange.unlimited(column.schema(), column.table(),
					column.column(), column.typeName())).toList();
		}
		// The catalog does not have the start value.
		final BigDecimal start = BigDecimal.valueOf(increment.signum());
		return new SequenceState(target, start, min, limit, increment, cycle, next, null, ranges, false);
	}

	// --------------------------------------------------------------- indexes

	@Override
	public CatalogRead<IndexState> readIndexes(final Connection connection, final int timeoutSeconds)
			throws SQLException {
		try (Statement statement = statement(connection, timeoutSeconds)) {
			final Views views = views(statement);
			final Map<List<String>, List<String>> partitions = new HashMap<>();
			unusable(statement, partitionSql(views.prefix), partitions);
			unusable(statement, subpartitionSql(views.prefix), partitions);
			final List<IndexState> states = new ArrayList<>();
			try (ResultSet rs = statement.executeQuery("SELECT OWNER, INDEX_NAME, TABLE_OWNER, TABLE_NAME, STATUS, "
					+ "FUNCIDX_STATUS FROM " + views.prefix + "INDEXES WHERE INDEX_TYPE <> 'LOB' AND SECONDARY = 'N' "
					+ "AND DROPPED = 'NO' AND " + userSchemas("OWNER")
					+ " ORDER BY TABLE_OWNER, TABLE_NAME, INDEX_NAME, OWNER")) {
				while (rs.next()) {
					final String owner = rs.getString("OWNER");
					final String name = rs.getString("INDEX_NAME");
					final String tableOwner = rs.getString("TABLE_OWNER");
					states.add(index(
							new DiagnosticTarget(null, tableOwner, "INDEX", rs.getString("TABLE_NAME"),
									owner.equals(tableOwner) ? name : owner + "." + name),
							"UNUSABLE".equals(rs.getString("STATUS")), "DISABLED".equals(rs.getString("FUNCIDX_STATUS")),
							partitions.getOrDefault(List.of(owner, name), List.of())));
				}
			}
			return views.read(states, "INDEXES", "IND_PARTITIONS", "IND_SUBPARTITIONS");
		}
	}

	static IndexState index(final DiagnosticTarget target, final boolean unusable, final boolean functionDisabled,
			final List<String> partitions) {
		if (functionDisabled) {
			return new IndexState(target, IndexState.Status.INVALID,
					"A function that it uses is missing or invalid, or the index was disabled. "
							+ "Changes of the table can fail.",
					"Make the function valid again and run ALTER INDEX ... ENABLE or REBUILD, or drop the index.");
		}
		final String effect = " Changes of the table fail when the index enforces a unique or primary key.";
		if (unusable) {
			return new IndexState(target, IndexState.Status.INVALID,
					"It is UNUSABLE, for example since its table was moved." + effect, "Run ALTER INDEX ... REBUILD.");
		}
		if (!partitions.isEmpty()) {
			final int more = partitions.size() - MAX_LISTED;
			return new IndexState(target, IndexState.Status.INVALID,
					"Unusable partitions: " + String.join(", ", partitions.subList(0, Math.min(MAX_LISTED, partitions.size())))
							+ (more > 0 ? " and " + more + " more." : ".") + effect,
					"Run ALTER INDEX ... REBUILD PARTITION or REBUILD SUBPARTITION for each of them.");
		}
		return new IndexState(target, IndexState.Status.USABLE, null);
	}

	/**
	 * A partial index is unusable on purpose for the table partitions with
	 * {@code INDEXING OFF}.
	 */
	private static String partitionSql(final String views) {
		return "SELECT p.INDEX_OWNER, p.INDEX_NAME, p.PARTITION_NAME FROM " + views + "IND_PARTITIONS p "
				+ "WHERE p.STATUS = 'UNUSABLE' AND " + userSchemas("p.INDEX_OWNER") + " AND NOT EXISTS (SELECT 1 FROM "
				+ partialIndexes(views) + "WHERE i.OWNER = p.INDEX_OWNER AND i.INDEX_NAME = p.INDEX_NAME "
				+ "AND i.INDEXING = 'PARTIAL' AND t.PARTITION_POSITION = p.PARTITION_POSITION AND t.INDEXING = 'OFF') "
				+ "ORDER BY p.INDEX_OWNER, p.INDEX_NAME, p.PARTITION_POSITION";
	}

	private static String subpartitionSql(final String views) {
		return "SELECT s.INDEX_OWNER, s.INDEX_NAME, s.SUBPARTITION_NAME FROM " + views + "IND_SUBPARTITIONS s "
				+ "JOIN " + views + "IND_PARTITIONS p ON p.INDEX_OWNER = s.INDEX_OWNER AND p.INDEX_NAME = s.INDEX_NAME "
				+ "AND p.PARTITION_NAME = s.PARTITION_NAME WHERE s.STATUS = 'UNUSABLE' AND "
				+ userSchemas("s.INDEX_OWNER") + " AND NOT EXISTS (SELECT 1 FROM " + partialIndexes(views) + "JOIN "
				+ views + "TAB_SUBPARTITIONS u ON u.TABLE_OWNER = t.TABLE_OWNER AND u.TABLE_NAME = t.TABLE_NAME "
				+ "AND u.PARTITION_NAME = t.PARTITION_NAME WHERE i.OWNER = s.INDEX_OWNER "
				+ "AND i.INDEX_NAME = s.INDEX_NAME AND i.INDEXING = 'PARTIAL' "
				+ "AND t.PARTITION_POSITION = p.PARTITION_POSITION "
				+ "AND u.SUBPARTITION_POSITION = s.SUBPARTITION_POSITION AND u.INDEXING = 'OFF') "
				+ "ORDER BY s.INDEX_OWNER, s.INDEX_NAME, p.PARTITION_POSITION, s.SUBPARTITION_POSITION";
	}

	/** The partitions of a local index have the positions of those of its table. */
	private static String partialIndexes(final String views) {
		return views + "INDEXES i JOIN " + views + "PART_INDEXES l ON l.OWNER = i.OWNER AND l.INDEX_NAME = i.INDEX_NAME "
				+ "AND l.LOCALITY = 'LOCAL' JOIN " + views + "TAB_PARTITIONS t ON t.TABLE_OWNER = i.TABLE_OWNER "
				+ "AND t.TABLE_NAME = i.TABLE_NAME ";
	}

	private static void unusable(final Statement statement, final String sql,
			final Map<List<String>, List<String>> partitions) throws SQLException {
		try (ResultSet rs = statement.executeQuery(sql)) {
			while (rs.next()) {
				partitions.computeIfAbsent(List.of(rs.getString(1), rs.getString(2)), key -> new ArrayList<>())
						.add(rs.getString(3));
			}
		}
	}

	// ----------------------------------------------------------- constraints

	/** A constraint of a view is never enforced; it only informs the optimizer. */
	@Override
	public CatalogRead<ConstraintState> readConstraints(final Connection connection, final int timeoutSeconds)
			throws SQLException {
		try (Statement statement = statement(connection, timeoutSeconds)) {
			final Views views = views(statement);
			final List<ConstraintState> states = new ArrayList<>();
			try (ResultSet rs = statement.executeQuery("SELECT OWNER, TABLE_NAME, CONSTRAINT_NAME, CONSTRAINT_TYPE, "
					+ "STATUS, VALIDATED, SEARCH_CONDITION_VC FROM " + views.prefix + "CONSTRAINTS "
					+ "WHERE CONSTRAINT_TYPE IN ('C', 'P', 'U', 'R') AND VIEW_RELATED IS NULL "
					+ "AND TABLE_NAME NOT LIKE 'BIN$%' AND " + userSchemas("OWNER")
					+ " ORDER BY OWNER, TABLE_NAME, CONSTRAINT_NAME")) {
				while (rs.next()) {
					final ConstraintState.Status status = status("ENABLED".equals(rs.getString("STATUS")),
							"VALIDATED".equals(rs.getString("VALIDATED")));
					states.add(new ConstraintState(
							new DiagnosticTarget(null, rs.getString("OWNER"), "CONSTRAINT", rs.getString("TABLE_NAME"),
									rs.getString("CONSTRAINT_NAME")),
							kind(rs.getString("CONSTRAINT_TYPE"), rs.getString("SEARCH_CONDITION_VC")), status,
							switch (status) {
							case VALID -> null;
							case NOT_VALIDATED -> "Correct the rows that violate it, then run ALTER TABLE ... MODIFY "
									+ "CONSTRAINT ... VALIDATE.";
							case NOT_ENFORCED -> "Check that this is intended; otherwise run ALTER TABLE ... ENABLE "
									+ "VALIDATE CONSTRAINT, which fails when a row violates it.";
							}));
				}
			}
			return views.read(states, "CONSTRAINTS");
		}
	}

	/** Disabled but validated means that the server refuses every change of the table. */
	static ConstraintState.Status status(final boolean enabled, final boolean validated) {
		return validated ? ConstraintState.Status.VALID
				: enabled ? ConstraintState.Status.NOT_VALIDATED : ConstraintState.Status.NOT_ENFORCED;
	}

	static String kind(final String type, final String condition) {
		return switch (type) {
		case "P" -> "primary key";
		case "U" -> "unique";
		case "R" -> "foreign key";
		default -> condition != null && condition.matches("\"[^\"]+\" IS NOT NULL") ? "not-null" : "check";
		};
	}
}
