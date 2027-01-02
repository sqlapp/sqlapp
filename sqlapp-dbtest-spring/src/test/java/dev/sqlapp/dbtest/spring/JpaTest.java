/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.dbtest.spring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.orm.jpa.EntityManagerHolder;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.orm.jpa.DefaultJpaDialect;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.context.transaction.AfterTransaction;
import org.springframework.test.context.transaction.TestTransaction;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import dev.sqlapp.dbtest.DataSet;
import dev.sqlapp.dbtest.DbTest;
import dev.sqlapp.dbtest.DbTestException;
import dev.sqlapp.dbtest.ExpectedDataSet;
import dev.sqlapp.dbtest.LoadOptions;
import dev.sqlapp.dbtest.LoadStrategy;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.Id;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.Table;

@SpringJUnitConfig
@Transactional
class JpaTest {

	@Entity(name = "User")
	@Table(name = "users")
	public static class User {
		@Id
		Integer id;
		String name;

		protected User() {
		}

		User(final Integer id, final String name) {
			this.id = id;
			this.name = name;
		}
	}

	@Configuration
	static class Config {
		@Bean
		DataSource dataSource() {
			return TestDatabase.create();
		}

		@Bean
		LocalContainerEntityManagerFactoryBean entityManagerFactory(final DataSource dataSource) {
			final var factory = new LocalContainerEntityManagerFactoryBean();
			factory.setDataSource(dataSource);
			factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
			factory.setManagedTypes(org.springframework.orm.jpa.persistenceunit.PersistenceManagedTypes
					.of(User.class.getName()));
			return factory;
		}

		@Bean
		JpaTransactionManager transactionManager(final EntityManagerFactory factory) {
			return new JpaTransactionManager(factory);
		}
	}

	@Autowired
	DataSource dataSource;
	@Autowired
	EntityManagerFactory factory;
	@PersistenceContext
	EntityManager entityManager;

	@AfterTransaction
	void nothingIsCommitted() {
		assertEquals("before", TestDatabase.committed(dataSource));
	}

	private DbTest db() {
		return DbTest.of(dataSource).relativeTo(JpaTest.class);
	}

	@Test
	@DataSet("users.yml")
	@ExpectedDataSet("renamed.yml")
	void pendingChangesAreComparedWithoutAnExplicitFlush() {
		entityManager.find(User.class, 1).name = "Sato";
	}

	@Test
	void changesThatArePendingBeforeLoadingAreNotLost() {
		entityManager.persist(new User(50, "pending"));
		db().load(new LoadOptions(LoadStrategy.INSERT, dev.sqlapp.dbtest.SyncCounters.AUTO), "users.yml");
		assertEquals(List.of("Satoh", "Suzuki", "pending", "before"),
				entityManager.createQuery("SELECT u.name FROM User u ORDER BY u.id", String.class).getResultList());
	}

	@Test
	void pendingChangesDoNotOverwriteLoadedRows() {
		entityManager.persist(new User(1, "pending"));
		db().load("users.yml");
		entityManager.flush();
		db().assertMatches("users.yml");
	}

	@Test
	void anEntityReadBeforeLoadingIsReadAgain() {
		entityManager.persist(new User(1, "old"));
		final User old = entityManager.find(User.class, 1);
		db().load("users.yml");
		final User loaded = entityManager.find(User.class, 1);
		assertEquals("Satoh", loaded.name);
		assertEquals("old", old.name);
	}

	@Test
	void comparingKeepsTheEntitiesAttached() {
		db().load("users.yml");
		final User user = entityManager.find(User.class, 1);
		db().assertMatches("users.yml");
		assertSame(user, entityManager.find(User.class, 1));
	}

	@Test
	void aTransactionMarkedForRollbackIsComparedToo() {
		db().load("users.yml");
		entityManager.find(User.class, 1).name = "Sato";
		final var holder = (EntityManagerHolder) TransactionSynchronizationManager.getResource(factory);
		holder.getEntityManager().getTransaction().setRollbackOnly();
		db().assertMatches("renamed.yml");
	}

	@Test
	void aFailedFlushFailsTheTestWithItsCause() {
		entityManager.persist(new User(50, "a name that is much longer than twenty characters"));
		final var failure = assertThrows(DbTestException.class, () -> db().load("users.yml"));
		assertTrue(failure.getMessage().startsWith("Cannot write the pending JPA changes of the test"),
				failure.getMessage());
		assertNotNull(failure.getCause());
	}

	@Test
	void aTransactionThatHidesItsConnectionIsAnError() {
		TestTransaction.end();
		final var manager = new JpaTransactionManager(factory);
		manager.setJpaDialect(new DefaultJpaDialect());
		new TransactionTemplate(manager).executeWithoutResult(status -> {
			final var failure = assertThrows(DbTestException.class, () -> db().load("users.yml"));
			assertTrue(failure.getMessage().contains("does not expose its JDBC connection"), failure.getMessage());
		});
	}

	@Test
	void aPersistenceContextOutsideAJdbcTransactionIsLeftAlone() {
		TestTransaction.end();
		new TransactionTemplate(new DataSourceTransactionManager(dataSource)).executeWithoutResult(status -> {
			entityManager.find(User.class, 99);
			db().load("users.yml");
			db().assertMatches("users.yml");
			status.setRollbackOnly();
		});
	}
}
