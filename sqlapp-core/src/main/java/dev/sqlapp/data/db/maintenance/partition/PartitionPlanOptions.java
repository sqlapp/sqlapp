package dev.sqlapp.data.db.maintenance.partition;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.Table;

/**
 * Options of {@link PartitionMaintenance#plan}.
 *
 * @param dialect      dialect of the database, or {@code null} to use the
 *                     dialect of the catalog
 * @param environment  observed facts about the database, or {@code null} when
 *                     not observed; unknown facts are reported, not guessed
 * @param baseTime     time every policy is planned for, or {@code null} to take
 *                     the current time once at the start
 * @param defaultRows  reads default partitions, to find rows of new partitions
 *                     in them, or {@code null}: the plan then only warns that a
 *                     default partition exists
 * @param keys         resolves expression partition keys, or {@code null}: an
 *                     expression key is then not supported
 * @param emptyChecker checks whether a non-partitioned table is empty during
 *                     initialization planning, or {@code null} when planning
 *                     offline without a database connection
 */
public record PartitionPlanOptions(Dialect dialect, PartitionEnvironment environment, Instant baseTime,
		DefaultPartitionRows.Reader defaultRows, PartitionKey.Resolver keys, TableEmptyChecker emptyChecker,
		TableBlockerChecker blockerChecker) {

	/**
	 * Checks live-database blockers for empty-table initialization.
	 */
	@FunctionalInterface
	public interface TableBlockerChecker {
		java.util.List<PartitionPlanIssue> check(Table table, PartitionPolicy policy);

		static TableBlockerChecker of(Connection connection, PartitionApplySupport support) {
			if (connection == null || support == null) {
				return null;
			}
			return (table, policy) -> {
				try {
					return support.checkInitializeBlockers(connection, table, policy);
				} catch (SQLException e) {
					throw new IllegalStateException("Failed to check initialization blockers for " + table.getName()
							+ ": " + e.getMessage(), e);
				}
			};
		}
	}

	/**
	 * Options without a live blocker checker.
	 */
	public PartitionPlanOptions(Dialect dialect, PartitionEnvironment environment, Instant baseTime,
			DefaultPartitionRows.Reader defaultRows, PartitionKey.Resolver keys, TableEmptyChecker emptyChecker) {
		this(dialect, environment, baseTime, defaultRows, keys, emptyChecker, null);
	}

	/**
	 * Probes whether a table is empty using a single-row check (never COUNT(*)).
	 */
	@FunctionalInterface
	public interface TableEmptyChecker {
		PartitionApplySupport.EmptyTableCheck check(Table table);

		/**
		 * Builds a checker backed by a live connection and {@link PartitionApplySupport}.
		 */
		static TableEmptyChecker of(Connection connection, PartitionApplySupport support) {
			if (connection == null || support == null) {
				return null;
			}
			return table -> {
				try {
					return support.checkTableEmpty(connection, table.getSchemaName(), table.getName());
				} catch (SQLException e) {
					throw new IllegalStateException("Failed to check whether table " + table.getName() + " is empty: "
							+ e.getMessage(), e);
				}
			};
		}
	}

	/**
	 * Options without an empty-table checker.
	 */
	public PartitionPlanOptions(Dialect dialect, PartitionEnvironment environment, Instant baseTime,
			DefaultPartitionRows.Reader defaultRows, PartitionKey.Resolver keys) {
		this(dialect, environment, baseTime, defaultRows, keys, null);
	}

	/**
	 * Options without a resolver of expression keys.
	 */
	public PartitionPlanOptions(Dialect dialect, PartitionEnvironment environment, Instant baseTime,
			DefaultPartitionRows.Reader defaultRows) {
		this(dialect, environment, baseTime, defaultRows, null, null);
	}

	/**
	 * Options without a reader of default partitions.
	 */
	public PartitionPlanOptions(Dialect dialect, PartitionEnvironment environment, Instant baseTime) {
		this(dialect, environment, baseTime, null, null, null);
	}

	public static PartitionPlanOptions defaults() {
		return new PartitionPlanOptions(null, null, null);
	}
}
