package dev.sqlapp.data.db.maintenance.index;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Collection;
import java.util.List;

import dev.sqlapp.data.db.maintenance.TableIdentity;

/**
 * Dialect operations of index maintenance. Catalog reads are set-based for the requested
 * object set; each dialect documents its queries and unavoidable exceptions. The session lock and
 * timeouts come from
 * {@link dev.sqlapp.data.db.dialect.Dialect#createMaintenanceSessionSupport()}.
 */
public interface IndexMaintenanceSupport {

	/** Dialect-specific policy validation, or null. */
	default String policyProblem(IndexPolicy policy) {
		return null;
	}

	/**
	 * Executes a planned operation, with the caller's configured JDBC timeout.
	 *
	 * @param lockTimeout longest wait for one lock, for a database whose session
	 *                    setting does not cover the operation
	 */
	default void execute(Connection connection, java.sql.Statement statement, IndexPlanItem item, String sql,
			java.time.Duration lockTimeout) throws SQLException {
		statement.execute(sql);
	}

	/**
	 * @return what the connected database can do
	 */
	IndexEnvironment environment(Connection connection) throws SQLException;

	/**
	 * @return every user table of the connected database
	 */
	List<TableIdentity> tables(Connection connection) throws SQLException;

	/**
	 * Measures every index partition of the tables, normalized to the leaf level of
	 * the in-row data. An index that is not measured (disabled, heap, columnstore
	 * and so on) is returned with {@code measured == false}, so that its exclusion
	 * is reported. A TABLE unit can instead be explicitly rebuilt without measurements.
	 *
	 * @param tableIds object IDs of the tables
	 * @param mode     scan mode
	 */
	List<IndexMeasurement> measure(Connection connection, Collection<Long> tableIds, IndexPolicy.ScanMode mode)
			throws SQLException;

	/**
	 * @return why the user cannot measure indexes, or {@code null}
	 */
	String readPermissionProblem(Connection connection) throws SQLException;

	/**
	 * @return why the user cannot alter the indexes of the table, or {@code null}
	 */
	String alterPermissionProblem(Connection connection, TableIdentity table) throws SQLException;

	/** @return {@code ALTER INDEX ... REORGANIZE} of the index partition */
	String reorganize(IndexMeasurement measurement);

	/**
	 * @param item               a {@code REBUILD} item
	 * @param settings           the rebuild settings of the policy
	 * @param maxDurationMinutes {@code MAX_DURATION} of a resumable rebuild, from 1
	 * @return {@code ALTER INDEX ... REBUILD} of the index partition. A database
	 *         that rebuilds several indexes together returns the same statement for
	 *         each of them, and it runs once
	 */
	String rebuild(IndexPlanItem item, IndexPolicy.Rebuild settings, long maxDurationMinutes);

	/**
	 * The statement to run once for a table after its operations, for a database
	 * whose measurements would otherwise still show the state before them.
	 *
	 * @param table   the table
	 * @param applied the items that were applied, at least one
	 * @return the statement, or {@code null} when nothing is needed
	 */
	default String afterOperations(TableIdentity table, List<IndexPlanItem> applied) {
		return null;
	}

	/** @return the statement that resumes the paused rebuild of the index */
	String resume(IndexMeasurement measurement, long maxDurationMinutes);

	/** @return the statement that aborts the paused rebuild of the index */
	String abort(IndexMeasurement measurement);

	/**
	 * @return the paused resumable rebuild of the index, or {@code null}
	 */
	IndexMeasurement.PausedRebuild paused(Connection connection, IndexMeasurement measurement) throws SQLException;
}
