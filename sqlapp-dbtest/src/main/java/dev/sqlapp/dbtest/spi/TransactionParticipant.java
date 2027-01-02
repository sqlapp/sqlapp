/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.dbtest.spi;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Optional;

import javax.sql.DataSource;

/**
 * Lets loading and comparing join a transaction that something else manages.
 * Implementations are found with {@link java.util.ServiceLoader}.
 */
public interface TransactionParticipant {

	/**
	 * @return the connection of the current transaction that manages this
	 *         {@code DataSource}, or empty when there is none. The caller then uses a
	 *         connection of its own and commits
	 */
	Optional<Participation> join(DataSource dataSource) throws SQLException;

	/** The part of one load or comparison in the transaction. */
	interface Participation extends AutoCloseable {

		/** The connection, which the caller neither commits nor closes. */
		Connection connection();

		/**
		 * Opens a connection outside the transaction. It raises an identity counter where
		 * that would commit the transaction. The caller closes it.
		 */
		Connection openSeparate() throws SQLException;

		/** Writes changes that a persistence layer still holds back. Runs before loading and before comparing. */
		void flush();

		/** Makes a persistence layer forget rows that it has read. Runs after loading. */
		void clear();

		/** Gives the connection back. The transaction continues. */
		@Override
		void close();
	}
}
