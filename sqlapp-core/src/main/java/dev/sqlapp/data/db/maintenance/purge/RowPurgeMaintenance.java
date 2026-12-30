package dev.sqlapp.data.db.maintenance.purge;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;

import dev.sqlapp.data.converter.Converters;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue.Code;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue.Severity;
import dev.sqlapp.data.schemas.Table;

/**
 * Plans row purge against a database: reads the metadata of the tables in bulk,
 * runs the shared {@link RowPurgePlanner}, counts the rows when asked, and
 * computes the fingerprints an approved plan is checked with. Nothing is
 * changed.
 */
public final class RowPurgeMaintenance {

	private RowPurgeMaintenance() {
	}

	/**
	 * @param connection connection, read only
	 * @param dialect    dialect of the connection
	 * @param tables     the tables of the policies, read with their columns,
	 *                   constraints and indexes
	 * @param policies   policies in file order
	 * @param baseTime   time to plan for
	 * @param countMode  how to count the rows
	 * @return one result for each policy, in order
	 */
	public static List<RowPurgePolicyResult> plan(Connection connection, Dialect dialect, List<Table> tables,
			List<RowPurgePolicy> policies, Instant baseTime, CountMode countMode) throws SQLException {
		Objects.requireNonNull(baseTime, "baseTime");
		Objects.requireNonNull(countMode, "countMode");
		RowPurgeSupport support = dialect.createRowPurgeSupport();
		if (support == null || dialect.createMaintenanceSessionSupport() == null) {
			List<RowPurgePolicyResult> results = new ArrayList<>();
			for (RowPurgePolicy policy : policies) {
				results.add(new RowPurgePolicyResult(policy, null, RowPurgePolicyResult.Status.UNSUPPORTED, null, null,
						null, null, null, null, null, List.of(new RowPurgePlanIssue(Severity.ERROR, Code.UNSUPPORTED,
								"Row purge is not supported by " + dialect.getProductName()))));
			}
			return results;
		}
		List<RowPurgeSupport.Inspection> inspections = support.inspect(connection, tables);
		List<RowPurgeTableMetadata> metadata = inspections.stream().map(RowPurgeSupport.Inspection::metadata).toList();
		List<RowPurgePlan> plans = new RowPurgePlanner().plan(policies, metadata, baseTime);
		DatabaseMetaData meta = connection.getMetaData();
		String product = meta.getDatabaseProductName() + " " + meta.getDatabaseMajorVersion() + "."
				+ meta.getDatabaseMinorVersion();
		List<RowPurgePolicyResult> results = new ArrayList<>();
		for (RowPurgePlan plan : plans) {
			RowPurgeSupport.Inspection inspection = plan.target() == null ? null
					: find(inspections, plan.target().schemaName(), plan.target().tableName());
			results.add(complete(connection, support, plan, inspection, product, countMode));
		}
		return results;
	}

	private static RowPurgeSupport.Inspection find(List<RowPurgeSupport.Inspection> inspections, String schema,
			String table) {
		for (RowPurgeSupport.Inspection inspection : inspections) {
			Table t = inspection.metadata().table();
			if (Objects.equals(t.getSchemaName(), schema) && Objects.equals(t.getName(), table)) {
				return inspection;
			}
		}
		return null;
	}

	private static RowPurgePolicyResult complete(Connection connection, RowPurgeSupport support, RowPurgePlan plan,
			RowPurgeSupport.Inspection inspection, String product, CountMode countMode) throws SQLException {
		List<RowPurgePlanIssue> issues = new ArrayList<>(plan.issues());
		if (support.isInJvmRunLock()) {
			issues.add(new RowPurgePlanIssue(Severity.WARNING, Code.IN_JVM_RUN_LOCK,
					"The run lock keeps apart only runs of this JVM; runs of other processes are not excluded"));
		}
		TableIdentity table = inspection == null ? null : inspection.identity();
		Map<String, String> settings = Map.of();
		if (plan.target() != null && !plan.hasErrors()) {
			settings = support.executionSettings(connection, plan);
			issues.addAll(support.executionIssues(settings, plan));
			if (table == null) {
				issues.add(new RowPurgePlanIssue(Severity.ERROR, Code.TABLE_IDENTITY_UNKNOWN,
						"The table was not found in the database catalog"));
			}
		}
		boolean errors = issues.stream().anyMatch(RowPurgePlanIssue::isError);
		String sql = null;
		RowPurgePolicyResult.Estimate estimate = RowPurgePolicyResult.Estimate.NONE;
		if (plan.target() != null && !errors) {
			sql = support.deleteStatement(plan).sql();
			if (countMode != CountMode.NONE && plan.policy().action() != null) {
				try {
					estimate = count(connection, support, plan, countMode);
				} catch (SQLException e) {
					issues.add(new RowPurgePlanIssue(Severity.ERROR, Code.COUNT_FAILED,
							"The rows could not be counted: " + e.getMessage()));
					errors = true;
				}
			}
		}
		RowPurgePolicyResult.Status status = status(plan, issues, estimate);
		String policyFingerprint = policyFingerprint(plan.policy());
		String stateFingerprint = inspection == null ? null : stateFingerprint(product, inspection, plan, settings);
		String planId = sha256(String.join("\n", policyFingerprint, String.valueOf(stateFingerprint),
				canonical(plan.cutoff()), String.valueOf(sql), String.valueOf(plan.policy().action())));
		return new RowPurgePolicyResult(plan.policy(), plan, status, table, estimate, sql, settings, policyFingerprint,
				stateFingerprint, planId, issues);
	}

	private static RowPurgePolicyResult.Status status(RowPurgePlan plan, List<RowPurgePlanIssue> issues,
			RowPurgePolicyResult.Estimate estimate) {
		boolean unsupported = issues.stream().anyMatch(i -> i.isError() && (i.code() == Code.UNSUPPORTED
				|| i.code() == Code.UNSUPPORTED_COLUMN_TYPE || i.code() == Code.UNSUPPORTED_OPTION));
		if (unsupported) {
			return RowPurgePolicyResult.Status.UNSUPPORTED;
		}
		if (issues.stream().anyMatch(RowPurgePlanIssue::isError)) {
			return RowPurgePolicyResult.Status.VALIDATION_FAILED;
		}
		if (plan.policy().action() == null) {
			return RowPurgePolicyResult.Status.REPORT_ONLY;
		}
		return estimate.estimatedRows() != null && estimate.estimatedRows() == 0 ? RowPurgePolicyResult.Status.NO_CHANGE
				: RowPurgePolicyResult.Status.CHANGES;
	}

	private static RowPurgePolicyResult.Estimate count(Connection connection, RowPurgeSupport support,
			RowPurgePlan plan, CountMode mode) throws SQLException {
		RowPurgeStatement statement = support.countStatement(plan, mode);
		long limit = plan.policy().execution().maxRowsPerRun() + 1;
		try (PreparedStatement ps = connection.prepareStatement(statement.sql())) {
			bind(ps, statement, plan.cutoff(), limit);
			try (ResultSet rs = ps.executeQuery()) {
				rs.next();
				long rows = rs.getLong(1);
				if (mode == CountMode.BOUNDED) {
					long max = plan.policy().execution().maxRowsPerRun();
					return new RowPurgePolicyResult.Estimate(mode, Math.min(rows, max), rows > max);
				}
				return new RowPurgePolicyResult.Estimate(mode, rows, rows > plan.policy().execution().maxRowsPerRun());
			}
		}
	}

	/**
	 * Binds the parameters of a statement.
	 *
	 * @param statement the prepared statement
	 * @param sql       its parameters
	 * @param cutoff    value of {@link RowPurgeStatement.Marker#CUTOFF},
	 *                  {@link RowPurgeStatement.Marker#JDBC_CUTOFF} and each
	 *                  {@link RowPurgeStatement.EpochCutoff} or
	 *                  {@link RowPurgeStatement.TimestampCutoff}
	 * @param limit     value of {@link RowPurgeStatement.Marker#LIMIT}
	 */
	public static void bind(PreparedStatement statement, RowPurgeStatement sql, RowPurgeCutoff cutoff, long limit)
			throws SQLException {
		int index = 1;
		for (Object parameter : sql.parameters()) {
			if (parameter == RowPurgeStatement.Marker.CUTOFF) {
				statement.setObject(index++, cutoff.value());
			} else if (parameter == RowPurgeStatement.Marker.JDBC_CUTOFF) {
				statement.setObject(index++, jdbcValue(cutoff.value()));
			} else if (parameter instanceof RowPurgeStatement.EpochCutoff epoch) {
				statement.setLong(index++, epoch.value(cutoff));
			} else if (parameter instanceof RowPurgeStatement.TimestampCutoff timestamp) {
				statement.setTimestamp(index++, timestamp.value(cutoff));
			} else if (parameter == RowPurgeStatement.Marker.LIMIT) {
				if (limit <= Integer.MAX_VALUE) {
					statement.setInt(index++, (int) limit);
				} else {
					statement.setLong(index++, limit);
				}
			} else {
				statement.setObject(index++, parameter);
			}
		}
	}

	/**
	 * @param value a cutoff or a filter value
	 * @return a {@code java.time} date or time as its {@code java.sql} value;
	 *         another value as it is
	 * @throws IllegalArgumentException for a value with a time zone or an offset
	 */
	public static Object jdbcValue(Object value) {
		return switch (value) {
		case java.time.LocalDate date -> java.sql.Date.valueOf(date);
		case java.time.LocalDateTime dateTime -> java.sql.Timestamp.valueOf(dateTime);
		case java.time.LocalTime time -> Converters.standard().convertObject(time, java.sql.Time.class);
		case java.time.OffsetDateTime dateTime ->
			throw new IllegalArgumentException("A value with an offset has no java.sql value: " + dateTime);
		case java.time.ZonedDateTime dateTime ->
			throw new IllegalArgumentException("A value with a time zone has no java.sql value: " + dateTime);
		case null, default -> value;
		};
	}

	/**
	 * @return identity of the policy with its defaults resolved
	 */
	public static String policyFingerprint(RowPurgePolicy policy) {
		return sha256(policy.toString());
	}

	private static String stateFingerprint(String product, RowPurgeSupport.Inspection inspection, RowPurgePlan plan,
			Map<String, String> settings) {
		RowPurgeTableMetadata metadata = inspection.metadata();
		StringBuilder builder = new StringBuilder();
		builder.append(product).append('\n');
		TableIdentity identity = inspection.identity();
		builder.append(identity.id()).append('/').append(identity.uid()).append('\n');
		builder.append(metadata.table().getSchemaName()).append('.').append(metadata.table().getName()).append('\n');
		builder.append(metadata.kind()).append('\n');
		RowPurgePlan.Target target = plan.target();
		if (target != null) {
			builder.append(target.expiryColumn()).append(':').append(target.expiryType()).append('\n');
			builder.append(target.batchStrategy()).append(':').append(target.rowIdentityColumns()).append(':')
					.append(target.batchSize()).append('\n');
		}
		builder.append(new TreeSet<>(metadata.rangeIndexNames())).append('\n');
		metadata.incomingForeignKeys().stream()
				.map(fk -> fk.getSchemaName() + "." + fk.getTableName() + "." + fk.getName() + ":" + fk.getDeleteRule())
				.sorted(Comparator.naturalOrder()).forEach(fk -> builder.append(fk).append('\n'));
		builder.append(new TreeSet<>(metadata.deleteTriggerNames())).append('\n');
		builder.append(new TreeMap<>(settings)).append('\n');
		return sha256(builder.toString());
	}

	/**
	 * @return the typed cutoff as text, such as {@code TIMESTAMP:2026-09-01T00:00}
	 */
	public static String canonical(RowPurgeCutoff cutoff) {
		return cutoff == null ? "null" : cutoff.dataType().name() + ":" + cutoff.value();
	}

	static String sha256(String text) {
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}
}
