/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.dbtest.spring;

import java.util.ArrayList;
import java.util.List;

import javax.sql.DataSource;

import org.springframework.orm.jpa.EntityManagerFactoryInfo;
import org.springframework.orm.jpa.EntityManagerHolder;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import dev.sqlapp.dbtest.DbTestException;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;

/** The JPA persistence contexts of the current transaction. Loaded only when JPA is present. */
final class PersistenceContexts {

	private PersistenceContexts() {
	}

	static void flush(final DataSource dataSource) {
		for (final EntityManager entityManager : of(dataSource, true)) {
			try {
				entityManager.flush();
			} catch (final RuntimeException e) {
				throw new DbTestException("Cannot write the pending JPA changes of the test: " + e.getMessage(), e);
			}
		}
	}

	static void clear(final DataSource dataSource) {
		of(dataSource, true).forEach(EntityManager::clear);
	}

	/**
	 * Without the connection of the JPA transaction, rows would be committed although
	 * the test rolls back.
	 */
	static void requireExposedConnection(final DataSource dataSource) {
		if (!of(dataSource, false).isEmpty()) {
			throw new DbTestException("The current JPA transaction uses this DataSource but does not expose its JDBC"
					+ " connection. Set the JpaVendorAdapter or JpaDialect of the JPA provider, such as"
					+ " HibernateJpaVendorAdapter, and the DataSource on the EntityManagerFactory and the"
					+ " JpaTransactionManager");
		}
	}

	/** @param unknown whether to include a factory that does not report its {@code DataSource} */
	private static List<EntityManager> of(final DataSource dataSource, final boolean unknown) {
		final List<EntityManager> found = new ArrayList<>();
		TransactionSynchronizationManager.getResourceMap().forEach((key, value) -> {
			if (key instanceof final EntityManagerFactory factory && value instanceof final EntityManagerHolder holder
					&& holder.isSynchronizedWithTransaction()) {
				final DataSource used = factory instanceof final EntityManagerFactoryInfo info ? info.getDataSource()
						: null;
				if (used == null ? unknown : SpringTransactionParticipant.isSame(used, dataSource)) {
					final EntityManager entityManager = entityManager(holder);
					// One that only lives as long as another kind of transaction cannot write in it.
					if (entityManager != null && entityManager.getTransaction().isActive()) {
						found.add(entityManager);
					}
				}
			}
		});
		return found;
	}

	/** Null for a holder that has only a stateless JPA 4 entity agent, which has nothing to flush. */
	private static EntityManager entityManager(final EntityManagerHolder holder) {
		try {
			return holder.getEntityManager();
		} catch (final IllegalStateException e) {
			return null;
		}
	}
}
