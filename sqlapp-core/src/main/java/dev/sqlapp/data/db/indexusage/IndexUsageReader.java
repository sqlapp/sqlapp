/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.indexusage;

import java.sql.Connection;
import java.sql.SQLException;

/**
 * Reads index definitions and the usage statistics that the database already
 * collects. An implementation only reads, uses a number of statements that does
 * not depend on the number of indexes, and says what it could not see.
 */
public interface IndexUsageReader {

	/**
	 * @param timeoutSeconds timeout of each statement; 0 for none
	 * @return the indexes of user tables
	 */
	IndexUsageRead read(Connection connection, int timeoutSeconds) throws SQLException;
}
