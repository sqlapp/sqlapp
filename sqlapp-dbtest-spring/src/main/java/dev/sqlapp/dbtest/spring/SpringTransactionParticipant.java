/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.dbtest.spring;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Map;
import java.util.Optional;

import javax.sql.DataSource;

import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.ClassUtils;

import dev.sqlapp.dbtest.spi.TransactionParticipant;

/**
 * Joins the current Spring transaction when it manages the {@code DataSource}, and
 * keeps the JPA persistence contexts of that transaction in step.
 */
public final class SpringTransactionParticipant implements TransactionParticipant {

	private static final boolean JPA = isPresent("jakarta.persistence.EntityManager")
			&& isPresent("org.springframework.orm.jpa.EntityManagerHolder");

	private static boolean isPresent(final String className) {
		return ClassUtils.isPresent(className, SpringTransactionParticipant.class.getClassLoader());
	}

	@Override
	public Optional<Participation> join(final DataSource dataSource) throws SQLException {
		if (!TransactionSynchronizationManager.isActualTransactionActive()) {
			return Optional.empty();
		}
		final DataSource managed = managed(dataSource);
		if (managed == null) {
			if (JPA) {
				PersistenceContexts.requireExposedConnection(dataSource);
			}
			return Optional.empty();
		}
		final Connection connection = DataSourceUtils.getConnection(managed);
		try {
			if (connection.getAutoCommit()) {
				// Only kept for reuse: the transaction manages another DataSource.
				DataSourceUtils.releaseConnection(connection, managed);
				return Optional.empty();
			}
		} catch (final SQLException | RuntimeException e) {
			DataSourceUtils.releaseConnection(connection, managed);
			throw e;
		}
		return Optional.of(new SpringParticipation(connection, managed));
	}

	/**
	 * The {@code DataSource} under which a connection is bound to the transaction. It
	 * can be wrapped differently from the given one, for example in a
	 * {@code TransactionAwareDataSourceProxy}.
	 */
	private static DataSource managed(final DataSource dataSource) {
		if (TransactionSynchronizationManager.getResource(dataSource) instanceof ConnectionHolder) {
			return dataSource;
		}
		for (final Map.Entry<Object, Object> resource : TransactionSynchronizationManager.getResourceMap().entrySet()) {
			if (resource.getKey() instanceof final DataSource other && resource.getValue() instanceof ConnectionHolder
					&& isSame(other, dataSource)) {
				return other;
			}
		}
		return null;
	}

	static boolean isSame(final DataSource one, final DataSource other) {
		return target(one) == target(other);
	}

	private static DataSource target(final DataSource dataSource) {
		DataSource target = dataSource;
		while (target instanceof final DelegatingDataSource proxy && proxy.getTargetDataSource() != null) {
			target = proxy.getTargetDataSource();
		}
		return target;
	}

	private record SpringParticipation(Connection connection, DataSource dataSource) implements Participation {

		/** The target, because a transaction-aware proxy would return the connection of the transaction. */
		@Override
		public Connection openSeparate() throws SQLException {
			return target(dataSource).getConnection();
		}

		@Override
		public void flush() {
			if (JPA) {
				PersistenceContexts.flush(dataSource);
			}
		}

		@Override
		public void clear() {
			if (JPA) {
				PersistenceContexts.clear(dataSource);
			}
		}

		@Override
		public void close() {
			DataSourceUtils.releaseConnection(connection, dataSource);
		}
	}
}
