package dev.sqlapp.data.db.maintenance.purge;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.util.List;
import java.util.Map;

import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.schemas.Table;

/**
 * Database operations of row purge that belong to one dialect: the metadata the
 * Schema model does not hold, the batch {@code DELETE}, the count, and the
 * classification of failures. Session operations (run lock, timeouts, clock and
 * identity) come from
 * {@link dev.sqlapp.data.db.dialect.Dialect#createMaintenanceSessionSupport()}.
 * <p>
 * A batch {@code DELETE} must keep the predicate on the deleted rows: a key or
 * row locator alone must never delete a row that no longer matches.
 * </p>
 */
public interface RowPurgeSupport {

	/**
	 * A table as inspected for row purge.
	 *
	 * @param metadata input to the shared planner
	 * @param identity the table in the database
	 */
	record Inspection(RowPurgeTableMetadata metadata, TableIdentity identity) {
	}

	/**
	 * Reads, with set-based catalog queries, what the shared planner needs beyond
	 * the Schema model: table kind, batch strategy, indexes usable for a range
	 * scan, incoming foreign keys and {@code DELETE} triggers. It may complete the
	 * given tables with facts its catalog confirms, such as the enforcement of a
	 * unique key.
	 *
	 * @param connection connection
	 * @param tables     the tables of the policies, read with their columns,
	 *                   constraints and indexes
	 * @return one inspection for each table that exists
	 */
	List<Inspection> inspect(Connection connection, List<Table> tables) throws SQLException;

	/**
	 * @return the regular or partitioned table, or {@code null} when it does not
	 *         exist
	 */
	TableIdentity resolveTable(Connection connection, String schemaName, String tableName) throws SQLException;

	/**
	 * @param plan plan without errors
	 * @return the batch {@code DELETE}, with {@link RowPurgeStatement.Marker#LIMIT}
	 *         for the rows of the batch
	 */
	RowPurgeStatement deleteStatement(RowPurgePlan plan);

	/**
	 * @param plan plan without errors
	 * @param mode {@link CountMode#BOUNDED} or {@link CountMode#EXACT}
	 * @return the count, with {@link RowPurgeStatement.Marker#LIMIT} when bounded
	 */
	RowPurgeStatement countStatement(RowPurgePlan plan, CountMode mode);

	/**
	 * Settings of this connection that decide whether the batch strategy is safe,
	 * such as the binary log format of MySQL. They are part of the state
	 * fingerprint and are read again on the connection of the apply.
	 *
	 * @return the settings by name; empty when none matter
	 */
	default Map<String, String> executionSettings(Connection connection, RowPurgePlan plan) throws SQLException {
		return Map.of();
	}

	/**
	 * @return problems of {@link #executionSettings} for the plan; empty when the
	 *         strategy can run
	 */
	default List<RowPurgePlanIssue> executionIssues(Map<String, String> settings, RowPurgePlan plan) {
		return List.of();
	}

	/**
	 * @return what the user cannot do on the table to purge it, or {@code null}
	 */
	default String permissionProblem(Connection connection, TableIdentity table) throws SQLException {
		return null;
	}

	/**
	 * @return {@code true} when the run lock keeps apart only the runs of this JVM
	 */
	default boolean isInJvmRunLock() {
		return false;
	}

	/** Kinds of failure the apply handles differently. */
	enum FailureKind {
		/** A lock was not taken in time: the batch may be retried. */
		LOCK_TIMEOUT,
		/** The database chose the batch as a deadlock victim: it may be retried. */
		DEADLOCK,
		/** The statement ran longer than the statement timeout. */
		STATEMENT_TIMEOUT,
		/** The connection failed. */
		CONNECTION,
		/** A constraint, such as a restricting foreign key, rejected the delete. */
		CONSTRAINT,
		/** Another error. */
		OTHER
	}

	/**
	 * Classifies by SQLSTATE: {@code 40001} and {@code 40P01} are deadlocks or
	 * serialization failures, {@code 57014} and {@link SQLTimeoutException} a
	 * statement timeout, class {@code 08} the connection, class {@code 23} a
	 * constraint. A dialect adds its own lock timeout.
	 */
	default FailureKind classify(SQLException e) {
		String state = e.getSQLState();
		if (state != null) {
			if (state.equals("40001") || state.equals("40P01")) {
				return FailureKind.DEADLOCK;
			}
			if (state.equals("57014")) {
				return FailureKind.STATEMENT_TIMEOUT;
			}
			if (state.startsWith("08")) {
				return FailureKind.CONNECTION;
			}
			if (state.startsWith("23")) {
				return FailureKind.CONSTRAINT;
			}
		}
		if (e instanceof SQLTimeoutException) {
			return FailureKind.STATEMENT_TIMEOUT;
		}
		return FailureKind.OTHER;
	}
}
