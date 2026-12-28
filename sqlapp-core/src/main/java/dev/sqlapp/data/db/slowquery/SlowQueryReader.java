/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.slowquery;

import java.sql.Connection;
import java.sql.SQLException;

/**
 * Reads statement execution statistics from a database without changing server
 * configuration or running reported statements.
 */
public interface SlowQueryReader {

	/**
	 * Reads slow query statistics from the connected database.
	 *
	 * @param connection active JDBC connection
	 * @param options    read options
	 * @return slow query report
	 * @throws SQLException       when a catalog query fails unexpectedly
	 * @throws SlowQueryException when the source is unavailable, misconfigured,
	 *                            lacks privileges or options are incompatible
	 */
	SlowQueryReport read(Connection connection, SlowQueryReadOptions options) throws SQLException;
}
