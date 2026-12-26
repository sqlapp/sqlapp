/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.health;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Set;

/**
 * Reads the catalog of a live database for the health check. An implementation
 * only reads, uses a number of statements that does not depend on the number of
 * objects, and reports what it could not see instead of leaving it out.
 */
public interface HealthCatalogReader {

	/** Rule IDs of {@link HealthCheckRules} that this database supports. */
	Set<String> supportedRules();

	/**
	 * @param timeoutSeconds timeout of each statement; 0 for none
	 * @return the user sequences and identity columns
	 */
	CatalogRead<SequenceState> readSequences(Connection connection, int timeoutSeconds) throws SQLException;

	/**
	 * @param timeoutSeconds timeout of each statement; 0 for none
	 * @return the indexes of user tables
	 */
	CatalogRead<IndexState> readIndexes(Connection connection, int timeoutSeconds) throws SQLException;

	/**
	 * Called only when {@link #supportedRules()} has a constraint rule.
	 *
	 * @param timeoutSeconds timeout of each statement; 0 for none
	 * @return the constraints of user tables that can be in another state than valid
	 */
	default CatalogRead<ConstraintState> readConstraints(final Connection connection, final int timeoutSeconds)
			throws SQLException {
		throw new UnsupportedOperationException("The constraint rules are not supported.");
	}

	/**
	 * Called only when {@link #supportedRules()} has a wraparound rule.
	 *
	 * @param timeoutSeconds timeout of each statement; 0 for none
	 * @return every database of the server
	 */
	default CatalogRead<WraparoundState> readWraparound(final Connection connection, final int timeoutSeconds)
			throws SQLException {
		throw new UnsupportedOperationException("The wraparound rules are not supported.");
	}
}
