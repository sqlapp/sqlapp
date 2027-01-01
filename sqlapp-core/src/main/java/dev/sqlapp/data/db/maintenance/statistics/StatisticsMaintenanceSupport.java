package dev.sqlapp.data.db.maintenance.statistics;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Collection;
import java.util.List;

import dev.sqlapp.data.db.maintenance.TableIdentity;

/**
 * Dialect operations of statistics maintenance. The session lock and timeouts
 * come from
 * {@link dev.sqlapp.data.db.dialect.Dialect#createMaintenanceSessionSupport()}.
 */
public interface StatisticsMaintenanceSupport {

	/**
	 * Reads what the connected server can do. It is called first on each
	 * connection.
	 *
	 * @return why the connected server cannot maintain statistics, or {@code null}
	 */
	String unsupportedReason(Connection connection) throws SQLException;

	/** @return every user table of the connected database */
	List<TableIdentity> tables(Connection connection) throws SQLException;

	/**
	 * Reads every statistics object of the tables, without a statement for each
	 * table. Statistics that are never maintained or cannot be measured are returned
	 * with the reason, so that they are reported.
	 *
	 * @param tableIds IDs of the tables
	 */
	List<StatisticsMeasurement> measure(Connection connection, Collection<Long> tableIds) throws SQLException;

	/**
	 * @return why the user cannot update the statistics of the table, or
	 *         {@code null}
	 */
	String updatePermissionProblem(Connection connection, TableIdentity table) throws SQLException;

	/** @return the statement that updates the statistics */
	String update(StatisticsMeasurement measurement, StatisticsPolicy.Sample sample);
}
