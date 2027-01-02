/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.dbtest;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Optional;
import java.util.ServiceLoader;

import javax.sql.DataSource;

import dev.sqlapp.dbtest.spi.TransactionParticipant;
import dev.sqlapp.dbtest.spi.TransactionParticipant.Participation;

/** Supplies the connection of one call and says who owns its transaction. */
interface ConnectionSource {

	Scope open() throws SQLException;

	/**
	 * A connection for one call.
	 *
	 * @param connection    the connection
	 * @param owned         true when the engine commits or rolls back and closes it
	 * @param participation the joined transaction, or null
	 */
	record Scope(Connection connection, boolean owned, Participation participation) implements AutoCloseable {

		void flush() {
			if (participation != null) {
				participation.flush();
			}
		}

		void clear() {
			if (participation != null) {
				participation.clear();
			}
		}

		@Override
		public void close() throws SQLException {
			if (owned) {
				connection.close();
			} else if (participation != null) {
				participation.close();
			}
		}
	}

	/** Joins the transaction that manages the {@code DataSource}, if any, and owns a new connection otherwise. */
	static ConnectionSource of(final DataSource dataSource) {
		return () -> {
			for (final TransactionParticipant participant : ServiceLoader.load(TransactionParticipant.class)) {
				final Optional<Participation> joined = participant.join(dataSource);
				if (joined.isPresent()) {
					return new Scope(joined.get().connection(), false, joined.get());
				}
			}
			return new Scope(dataSource.getConnection(), true, null);
		};
	}

	static ConnectionSource borrowed(final Connection connection) {
		return () -> new Scope(connection, false, null);
	}
}
